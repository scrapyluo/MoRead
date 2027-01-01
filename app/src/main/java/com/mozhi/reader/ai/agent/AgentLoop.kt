package com.mozhi.reader.ai.agent

import com.mozhi.reader.ai.client.AiClientException
import com.mozhi.reader.ai.client.AiClientFactory
import com.mozhi.reader.ai.client.AiJson
import com.mozhi.reader.ai.client.ChatDelta
import com.mozhi.reader.ai.client.ChatUsageAccumulator
import com.mozhi.reader.ai.client.ChatMessage
import com.mozhi.reader.ai.client.ChatOptions
import com.mozhi.reader.ai.client.ChatPart
import com.mozhi.reader.ai.client.ChatRole
import com.mozhi.reader.ai.client.ResolvedChatClient
import com.mozhi.reader.ai.client.ToolCall
import com.mozhi.reader.ai.client.ToolSpec
import com.mozhi.reader.core.diag.trace.ApiTraceContext
import com.mozhi.reader.core.diag.trace.TracePolicy
import com.mozhi.reader.core.diag.trace.TracePurpose
import com.mozhi.reader.ai.memory.RollingSummarizer
import com.mozhi.reader.core.database.dao.ChatDao
import com.mozhi.reader.core.database.entity.MessageEntity
import com.mozhi.reader.core.database.entity.ModelRole
import com.mozhi.reader.core.library.AttachmentStore
import com.mozhi.reader.core.library.MessageAttachment
import com.mozhi.reader.core.usage.RelatedRoundIds
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What the UI sees while the agent works. */
sealed interface AgentEvent {
    /** Identity allocated before the first token AND before the database insert. */
    data class RoundStarted(val roundId: String) : AgentEvent

    /** Incremental assistant text of the current round. */
    data class Text(val text: String) : AgentEvent

    /**
     * 思维链增量。只上屏与落库，永不回传给模型——各方言都不接受自己吐出的 reasoning
     * 再作为历史喂回去。不产出 reasoning 的模型永远不会发出这个事件。
     */
    data class Reasoning(val text: String) : AgentEvent

    /**
     * 当前工具轮次的文字已持久化；UI 应在此刻将实时气泡交接给消息列表。
     * 显式轮次边界避免同一段文字同时以「已落库 + 流式」渲染两次。
     */
    data class RoundCommitted(val message: MessageEntity) : AgentEvent

    /** 工具开始执行；[callId] 让界面能把开始/完成更新到同一条时间线。 */
    data class ToolRun(
        val callId: String,
        val toolName: String,
        val displayName: String,
        /** 模型给出的原始参数 JSON，供界面压成一行摘要（如「检索：主角的身世」）。 */
        val arguments: String = "{}"
    ) : AgentEvent

    /** 工具执行结束；只给界面安全的状态摘要，不暴露整段检索原文。 */
    data class ToolFinished(
        val callId: String,
        val toolName: String,
        val displayName: String,
        val succeeded: Boolean,
        val detail: String,
        /**
         * 结果预览，成功时也给。仅用于「过程」卡展开后本地显示，
         * 已在 AgentLoop 内按上限截断，且从不写日志。
         */
        val resultPreview: String = ""
    ) : AgentEvent
}

/**
 * The agent loop of DEVELOPMENT_PLAN §4.4: stream a turn, execute any requested tools locally,
 * append their results, and go again — at most [MAX_ROUNDS] rounds. Every assistant turn and tool
 * result is persisted immediately, so a cancelled loop leaves a consistent, resumable history.
 * With no tools this degenerates to plain streaming with persistence.
 */
@Singleton
class AgentLoop @Inject constructor(
    private val chatDao: ChatDao,
    private val clientFactory: dagger.Lazy<AiClientFactory>,
    private val attachmentStore: dagger.Lazy<AttachmentStore>,
    private val rollingSummarizer: dagger.Lazy<RollingSummarizer>,
    private val toolExecutor: AgentToolExecutor = AgentToolExecutor()
) {
    private val toolRunner = ParallelToolRunner()

    /**
     * Streams one agent turn for the conversation's current history.
     *
     * [systemPrompt] 非空时在本轮用它替换历史里的 system 消息（不落库）：
     * 伴读会话每轮由 ContextBuilder 按最新进度/记忆重建系统提示词，
     * 落库的那份只是会话创建时的快照。
     *
     * [toolModelRole] 显式分配了与主模型不同的模型时，工具/检索轮改由它执行（见
     * [runWithStreamers]）；未分配、解析失败或与主模型相同时完全不启用，行为与单模型一致。
     */
    fun run(
        conversationId: Long,
        tools: List<AgentTool>,
        systemPrompt: String? = null,
        modelRole: ModelRole = ModelRole.CHAT,
        toolModelRole: ModelRole? = null,
        toolSystemPrompt: String? = null,
        keepToolsForAnswer: Boolean = true,
        maxRounds: Int = MAX_ROUNDS,
        tokenBudget: Int = 0,
        foldOldToolResults: Boolean = true,
        validateContext: suspend () -> Unit = {},
        usagePurpose: TracePurpose? = null,
        usageCallSite: String? = null
    ): Flow<AgentEvent> = flow {
        val resolved = clientFactory.get().forRole(modelRole)
        val main = object : Streamer {
            override fun stream(messages: List<ChatMessage>, tools: List<ToolSpec>): Flow<ChatDelta> =
                resolved.client.chatStream(messages, tools, resolved.options)

            override fun stream(
                messages: List<ChatMessage>,
                tools: List<ToolSpec>,
                trace: ApiTraceContext?
            ): Flow<ChatDelta> =
                resolved.client.chatStream(messages, tools, resolved.options.copy(trace = trace))
        }
        val planner = resolveToolPlanner(toolModelRole, resolved)?.let { plannerResolved ->
            object : Streamer {
                override fun stream(messages: List<ChatMessage>, tools: List<ToolSpec>): Flow<ChatDelta> =
                    plannerResolved.client.chatStream(messages, tools, plannerResolved.options)

                override fun stream(
                    messages: List<ChatMessage>,
                    tools: List<ToolSpec>,
                    trace: ApiTraceContext?
                ): Flow<ChatDelta> =
                    plannerResolved.client.chatStream(messages, tools, plannerResolved.options.copy(trace = trace))
            }
        }
        emitAll(
            runWithStreamers(
                conversationId = conversationId,
                tools = tools,
                systemPrompt = systemPrompt,
                maxRounds = maxRounds,
                tokenBudget = tokenBudget,
                foldOldToolResults = foldOldToolResults,
                validateContext = validateContext,
                toolSystemPrompt = toolSystemPrompt,
                keepToolsForAnswer = keepToolsForAnswer,
                usagePurpose = usagePurpose,
                usageCallSite = usageCallSite,
                mainStreamer = main,
                plannerStreamer = planner
            )
        )
    }

    /** 未分配（NotConfigured）、解析失败或与主模型相同时返回 null：不启用两段式。 */
    private suspend fun resolveToolPlanner(
        role: ModelRole?,
        main: ResolvedChatClient
    ): ResolvedChatClient? {
        if (role == null) return null
        val planner = try {
            clientFactory.get().forRole(role)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        return planner.takeIf {
            it.provider.id != main.provider.id || it.modelName != main.modelName
        }
    }

    /** One resolved model turn; injectable for tests. */
    fun interface Streamer {
        fun stream(messages: List<ChatMessage>, tools: List<ToolSpec>): Flow<ChatDelta>

        /** 带会话追踪的入口；默认实现忽略 trace，测试用的 2 参 lambda 不受影响。 */
        fun stream(
            messages: List<ChatMessage>,
            tools: List<ToolSpec>,
            trace: ApiTraceContext?
        ): Flow<ChatDelta> = stream(messages, tools)
    }

    /**
     * 段评讨论串等轻量场景的独立循环：历史由调用方内存组装，任何消息都不落
     * conversations/messages（讨论内容有自己的 annotation_replies 归宿，也不该
     * 污染统计口径与记忆固化）。工具执行与事件流和 [run] 同构。
     */
    fun runDetached(
        history: List<ChatMessage>,
        tools: List<AgentTool>,
        maxRounds: Int = DETACHED_MAX_ROUNDS,
        modelRole: ModelRole = ModelRole.CHAT
    ): Flow<AgentEvent> = runDetachedWith(history, tools, maxRounds) {
        val resolved = clientFactory.get().forRole(modelRole)
        Streamer { messages, specs ->
            resolved.client.chatStream(messages, specs, resolved.options)
        }
    }

    internal fun runDetachedWith(
        history: List<ChatMessage>,
        tools: List<AgentTool>,
        maxRounds: Int,
        resolve: suspend () -> Streamer
    ): Flow<AgentEvent> = flow {
        if (history.none { it.role == ChatRole.USER }) throw AiClientException.Empty()
        val working = history.toMutableList()
        val streamer = resolve()
        val specs = tools.map { it.spec }
        val byName = tools.associateBy { it.spec.name }
        var producedText = false

        repeat(maxRounds.coerceAtLeast(1)) { round ->
            val text = StringBuilder()
            var requested: List<ToolCall> = emptyList()
            streamer.stream(working, specs).collect { delta ->
                when (delta) {
                    is ChatDelta.Text -> {
                        text.append(delta.text)
                        emit(AgentEvent.Text(delta.text))
                    }
                    is ChatDelta.Reasoning -> emit(AgentEvent.Reasoning(delta.text))
                    is ChatDelta.ToolCalls -> requested = delta.calls
                    is ChatDelta.Usage -> Unit
                }
            }

            if (requested.isEmpty()) {
                if (text.isBlank() && !producedText) throw AiClientException.Empty()
                return@flow
            }

            if (text.isNotBlank()) producedText = true
            working.add(ChatMessage(ChatRole.ASSISTANT, text.toString(), toolCalls = requested))
            executeTools(requested, byName, ConcurrentHashMap.newKeySet()).forEachIndexed { index, result ->
                working.add(ChatMessage(ChatRole.TOOL, result.content, toolCallId = requested[index].id))
            }

            if (round == maxRounds - 1 && !producedText) {
                val notice = "（已达到工具调用上限，回复基于目前掌握的信息）"
                emit(AgentEvent.Text(notice))
            }
        }
    }

    internal fun runWith(
        conversationId: Long,
        tools: List<AgentTool>,
        systemPrompt: String? = null,
        maxRounds: Int = MAX_ROUNDS,
        tokenBudget: Int = 0,
        foldOldToolResults: Boolean = true,
        validateContext: suspend () -> Unit = {},
        resolve: suspend () -> Streamer
    ): Flow<AgentEvent> = flow {
        emitAll(
            runWithStreamers(
                conversationId = conversationId,
                tools = tools,
                systemPrompt = systemPrompt,
                maxRounds = maxRounds,
                tokenBudget = tokenBudget,
                foldOldToolResults = foldOldToolResults,
                validateContext = validateContext,
                mainStreamer = resolve()
            )
        )
    }

    /**
     * 两段式伴读循环：[plannerStreamer] 非空时，工具/检索轮由它执行，主模型 [mainStreamer]
     * 只负责最终回答；planner 未提供时与原有单模型循环完全一致。
     *
     * planner 阶段的文字与思维链不展示、不落库，只保留真实工具调用与结果；`no_tools_needed`
     * 是只对 planner 可见的终止工具，不执行、不落库。planner 最多占用 [maxRounds] 的最后一轮
     * 之前，最后一轮/预算轮强制切回主模型。
     */
    internal fun runWithStreamers(
        conversationId: Long,
        tools: List<AgentTool>,
        systemPrompt: String? = null,
        maxRounds: Int = MAX_ROUNDS,
        tokenBudget: Int = 0,
        foldOldToolResults: Boolean = true,
        validateContext: suspend () -> Unit = {},
        toolSystemPrompt: String? = null,
        keepToolsForAnswer: Boolean = true,
        usagePurpose: TracePurpose? = null,
        usageCallSite: String? = null,
        mainStreamer: Streamer,
        plannerStreamer: Streamer? = null
    ): Flow<AgentEvent> = flow {
        val entities = chatDao.getMessages(conversationId)
        val conversation = chatDao.getConversation(conversationId)
        val consolidatedThrough = conversation?.memoryConsolidatedThroughMessageId ?: 0L
        val persistedSystem = entities
            .takeWhile { it.role == ChatRole.SYSTEM.wire }
            .map(::toChatMessage)
        // 只有最新一条 user 消息重发真实图片/文件内容，历史轮降级为占位标记控成本
        val lastUserId = entities.lastOrNull { it.role == ChatRole.USER.wire }?.id
        // 互动回答：最近几条保留原始界面源码（用户说「把滑块上限改成 30」时模型能照着改），
        // 更早的换成纯文字投影，几十 KB 的数据表不再每轮计费。
        val rawWidgetIds = entities
            .filter { it.role == ChatRole.ASSISTANT.wire && it.id > consolidatedThrough && isInteractiveReply(it.content) }
            .takeLast(KEEP_RAW_WIDGET_REPLIES)
            .mapTo(hashSetOf()) { it.id }
        val persisted = entities
            .filter { it.id > consolidatedThrough && it.role != ChatRole.SYSTEM.wire }
            .map { entity ->
                if (entity.id == lastUserId) {
                    toChatMessage(entity).copy(parts = hydrateParts(entity))
                } else {
                    toChatMessage(entity, compactWidgets = entity.id !in rawWidgetIds)
                }
            }
        val system = systemPrompt?.let { listOf(ChatMessage(ChatRole.SYSTEM, it)) }
            ?: persistedSystem
        // 前情提要补的是「已滑出 20 条窗口、又没攒够 30 条去固化」那段的裂缝。
        // 与 systemPrompt 覆写同一纪律：只在组装请求时注入，永不作为消息落库。
        val summary = rollingSummarizer.get()
            .block(conversation?.rollingSummary.orEmpty())
            ?.let { listOf(ChatMessage(ChatRole.SYSTEM, it)) }
            .orEmpty()
        val rest = pairToolResults(persisted)
        val windowed = rest.drop(windowStart(rest))
        val requestHistory = if (foldOldToolResults) foldEarlierToolResults(windowed) else windowed
        val history = (system + summary + requestHistory).toMutableList()
        if (history.none { it.role == ChatRole.USER }) throw AiClientException.Empty()
        val specs = tools.map { it.spec }
        val byName = tools.associateBy { it.spec.name }
        val plannerSystem = toolSystemPrompt?.takeIf { it.isNotBlank() }
            ?: (systemPrompt?.takeIf { it.isNotBlank() }?.let { it + "\n\n" + PLANNER_FALLBACK_INSTRUCTION }
                ?: PLANNER_FALLBACK_INSTRUCTION)
        val plannerSpecs = specs + NO_TOOLS_NEEDED_SPEC
        var producedText = false

        val roundLimit = maxRounds.coerceIn(1, MAX_ROUNDS)
        var cumulativeTokens = 0L
        val failedCalls = ConcurrentHashMap.newKeySet<String>()
        // 本回合最近一条成功落库的 assistant 消息，以及还没有归属消息的规划轮 roundId。
        var lastAssistant: MessageEntity? = null
        val pendingRelatedRoundIds = mutableListOf<String>()
        // 工具阶段至少要给主模型留一轮作答；没有 planner 时整段逻辑与原有单模型循环一致。
        var planning = plannerStreamer != null && roundLimit > 1
        repeat(roundLimit) { round ->
            // Multi-book conversations must recheck frozen consent before sending ANY history.
            validateContext()
            val budgetReached = tokenBudget > 0 && round > 0 && cumulativeTokens >= tokenBudget.toLong()
            val lastRound = round == roundLimit - 1
            if (planning && (budgetReached || lastRound)) planning = false
            val usePlanner = planning
            // 最后一轮、达到预算或关闭回答轮工具时不再提供工具，让模型基于已有资料作答。
            val toolsForRound = when {
                usePlanner -> plannerSpecs
                budgetReached || lastRound || !keepToolsForAnswer -> emptyList()
                else -> specs
            }
            val activeStreamer = if (usePlanner) plannerStreamer!! else mainStreamer
            val activeHistory = if (usePlanner) plannerRequestHistory(history, plannerSystem) else history
            val roundId = UUID.randomUUID().toString()
            val trace = if (TracePolicy.isCompanionType(conversation?.type)) {
                ApiTraceContext(
                    conversationId = conversationId,
                    purpose = usagePurpose
                        ?: if (usePlanner) TracePurpose.TOOL_PLANNER else TracePurpose.MAIN_ANSWER,
                    roundId = roundId,
                    callSite = usageCallSite
                        ?: if (usePlanner) "AgentLoop.planner" else "AgentLoop.main"
                )
            } else {
                null
            }
            emit(AgentEvent.RoundStarted(roundId))
            val text = StringBuilder()
            // 思维链按轮累积：它属于「这一条回复是怎么想出来的」，跟着该轮的 assistant 消息落库。
            val reasoning = StringBuilder()
            val usage = ChatUsageAccumulator()
            var requested: List<ToolCall> = emptyList()
            activeStreamer.stream(activeHistory, toolsForRound, trace).collect { delta ->
                when (delta) {
                    is ChatDelta.Text -> {
                        text.append(delta.text)
                        // 工具模型的文字一律不展示：它只负责决定工具调用，回答由主模型生成。
                        if (!usePlanner) emit(AgentEvent.Text(delta.text))
                    }
                    is ChatDelta.Reasoning -> {
                        reasoning.append(delta.text)
                        if (!usePlanner) emit(AgentEvent.Reasoning(delta.text))
                    }
                    is ChatDelta.ToolCalls -> requested = delta.calls
                    is ChatDelta.Usage -> usage.accept(delta)
                }
            }
            cumulativeTokens += roundTokenUsage(usage, activeHistory, toolsForRound)

            validateContext()

            if (usePlanner) {
                val realCalls = requested.filter { it.name != NO_TOOLS_NEEDED }
                if (realCalls.isNotEmpty()) {
                    persistAssistant(
                        conversationId = conversationId,
                        content = "",
                        toolCalls = realCalls,
                        reasoning = "",
                        clientRoundId = roundId,
                        usage = usage,
                        relatedRoundIds = pendingRelatedRoundIds.toList()
                    )?.let { message ->
                        pendingRelatedRoundIds.clear()
                        lastAssistant = message
                        emit(AgentEvent.RoundCommitted(message))
                    }
                    history.add(ChatMessage(ChatRole.ASSISTANT, "", toolCalls = realCalls))
                    executeAndRecordTools(conversationId, realCalls, byName, failedCalls, history, trace)
                } else {
                    // 终止工具、纯文字或空回复都不会落库消息；但这一轮确实产生了用量记录，
                    // 把 roundId 挂到本回合已有消息上（通常是刚结束的工具轮过程卡），
                    // 首轮即结束时暂存，等主模型的下一条落库消息带上。
                    val previous = lastAssistant
                    if (previous != null) {
                        val updatedJson = RelatedRoundIds.append(previous.relatedRoundIdsJson, roundId)
                        chatDao.updateRelatedRoundIds(previous.id, updatedJson)
                        lastAssistant = previous.copy(relatedRoundIdsJson = updatedJson)
                    } else {
                        pendingRelatedRoundIds += roundId
                    }
                }
                // 终止工具、纯文字或空回复都结束工具阶段；文字丢弃，交给主模型作答。
                if (realCalls.isEmpty() || realCalls.size != requested.size) planning = false
                return@repeat
            }

            if (requested.isEmpty()) {
                val reply = text.toString()
                if (reply.isBlank() && !producedText) throw AiClientException.Empty()
                if (reply.isNotBlank()) {
                    persistAssistant(
                        conversationId = conversationId,
                        content = reply,
                        toolCalls = emptyList(),
                        reasoning = reasoning.toString(),
                        clientRoundId = roundId,
                        usage = usage,
                        relatedRoundIds = pendingRelatedRoundIds.toList()
                    )?.let { message ->
                        pendingRelatedRoundIds.clear()
                        lastAssistant = message
                        emit(AgentEvent.RoundCommitted(message))
                    }
                }
                return@flow
            }

            if (budgetReached || lastRound || !keepToolsForAnswer) {
                // 无工具轮次仍要求调用工具（少数模型可能如此）：不执行，提示并结束，避免留下无结果的调用。
                val notice = when {
                    budgetReached -> "（已达到本次提问的 token 预算，已基于现有资料作答）"
                    lastRound -> "（已达到单轮工具调用上限，回复基于目前掌握的信息）"
                    else -> "（本轮回答不提供工具，已基于现有资料作答）"
                }
                val reply = buildString {
                    if (text.isNotBlank()) append(text).append("\n\n")
                    append(notice)
                }
                persistAssistant(
                    conversationId = conversationId,
                    content = reply,
                    toolCalls = emptyList(),
                    reasoning = reasoning.toString(),
                    clientRoundId = roundId,
                    usage = usage,
                    relatedRoundIds = pendingRelatedRoundIds.toList()
                )?.let { message ->
                    pendingRelatedRoundIds.clear()
                    lastAssistant = message
                    emit(AgentEvent.RoundCommitted(message))
                }
                return@flow
            }

            if (text.isNotBlank()) producedText = true
            val committedMessage = persistAssistant(
                conversationId = conversationId,
                content = text.toString(),
                toolCalls = requested,
                reasoning = reasoning.toString(),
                clientRoundId = roundId,
                usage = usage,
                relatedRoundIds = pendingRelatedRoundIds.toList()
            )
            if (committedMessage != null) {
                pendingRelatedRoundIds.clear()
                lastAssistant = committedMessage
                emit(AgentEvent.RoundCommitted(committedMessage))
            }
            history.add(ChatMessage(ChatRole.ASSISTANT, text.toString(), toolCalls = requested))

            // 互不依赖的只读调用并发执行；落库与写回历史仍按模型给出的调用顺序。
            executeAndRecordTools(conversationId, requested, byName, failedCalls, history, trace)
        }
    }

    /** 互不依赖的只读调用并发执行；落库与写回历史仍按模型给出的调用顺序。 */
    private suspend fun FlowCollector<AgentEvent>.executeAndRecordTools(
        conversationId: Long,
        calls: List<ToolCall>,
        byName: Map<String, AgentTool>,
        failedCalls: MutableSet<String>,
        history: MutableList<ChatMessage>,
        trace: ApiTraceContext?
    ) {
        val results = executeTools(calls, byName, failedCalls, trace)
        calls.forEachIndexed { index, call ->
            val result = results[index]
            val toolCompletedAt = System.currentTimeMillis()
            chatDao.insertMessage(
                MessageEntity(
                    conversationId = conversationId,
                    role = ChatRole.TOOL.wire,
                    content = result.content,
                    toolCallId = call.id,
                    createdAt = toolCompletedAt
                )
            )
            chatDao.touchConversation(conversationId, toolCompletedAt)
            history.add(ChatMessage(ChatRole.TOOL, result.content, toolCallId = call.id))
        }
    }

    /**
     * 工具模型只看规划器提示词：用一段不含回答/引用规则的 system 替换主系统提示词，
     * 防止它按伴读回答提示词写正文；没有专用提示词时退回主提示词并追加规划指令。
     */
    private fun plannerRequestHistory(
        history: List<ChatMessage>,
        plannerSystem: String
    ): List<ChatMessage> {
        val index = history.indexOfFirst { it.role == ChatRole.SYSTEM }
        return if (index >= 0) {
            history.mapIndexed { i, message ->
                if (i == index) ChatMessage(ChatRole.SYSTEM, plannerSystem) else message
            }
        } else {
            listOf(ChatMessage(ChatRole.SYSTEM, plannerSystem)) + history
        }
    }

    private suspend fun FlowCollector<AgentEvent>.executeTools(
        calls: List<ToolCall>,
        byName: Map<String, AgentTool>,
        failedCalls: MutableSet<String>,
        trace: ApiTraceContext? = null
    ): List<ToolResult> = toolRunner.run(
        calls = calls,
        concurrencySafe = { call -> byName[call.name]?.concurrencySafe == true },
        execute = { call -> executeToolWithLocalRetry(call, byName[call.name], failedCalls, trace) }
    ) { progress ->
        val call = calls[progress.index]
        val displayName = byName[call.name]?.displayName ?: "调用 ${call.name}"
        when (progress) {
            is ParallelToolRunner.Progress.Started ->
                emit(AgentEvent.ToolRun(call.id, call.name, displayName, call.arguments))
            is ParallelToolRunner.Progress.Finished -> {
                val result = progress.result
                emit(AgentEvent.ToolFinished(
                    callId = call.id,
                    toolName = call.name,
                    displayName = displayName,
                    succeeded = result is ToolResult.Success,
                    detail = when (result) {
                        is ToolResult.Success -> if (result.partial) "部分完成" else "已完成"
                        is ToolResult.Failure -> result.content.take(MAX_TOOL_STATUS_CHARS)
                    },
                    resultPreview = result.content.take(MAX_TOOL_PREVIEW_CHARS)
                ))
            }
        }
    }

    /**
     * 本地消化可重试的工具失败，不额外请求模型；重试耗尽后把提示交给模型决定下一步。
     * 同一轮里完全相同的失败调用不再重复执行。
     */
    private suspend fun executeToolWithLocalRetry(
        call: ToolCall,
        tool: AgentTool?,
        failedCalls: MutableSet<String>,
        trace: ApiTraceContext? = null
    ): ToolResult {
        val signature = call.name + "\u0000" + call.arguments
        if (signature in failedCalls) {
            return ToolResult.Failure(
                "DUPLICATE_FAILED_CALL",
                "相同调用本轮已失败，未再次执行；请不要原样重试，换参数或基于已有信息回答。"
            )
        }
        var attempts = 0
        var result = toolExecutor.execute(call, tool, trace)
        while (result is ToolResult.Failure && result.code in RETRYABLE_TOOL_FAILURES && attempts < MAX_LOCAL_TOOL_RETRIES) {
            attempts++
            delay(LOCAL_TOOL_RETRY_DELAY_MS)
            result = toolExecutor.execute(call, tool, trace)
        }
        if (result is ToolResult.Failure) {
            failedCalls.add(signature)
            if (attempts > 0) {
                result = result.copy(
                    content = result.content +
                        "\n（应用已在本地重试 $attempts 次仍失败；请不要原样重试同一调用，请换参数或基于已有信息回答。）"
                )
            }
        }
        return result
    }

    /** 本轮消耗的 token：优先用 provider 上报值，缺失时按上下文字符数粗估。 */
    private fun roundTokenUsage(
        usage: ChatUsageAccumulator,
        history: List<ChatMessage>,
        tools: List<ToolSpec>
    ): Long {
        val reported = (usage.inputTokens ?: 0L) + (usage.outputTokens ?: 0L)
        if (reported > 0L) return reported
        val chars = history.sumOf { message ->
            message.content.length.toLong() + message.toolCalls.sumOf { it.arguments.length.toLong() }
        } + tools.sumOf { it.description.length.toLong() + it.parameters.toString().length.toLong() }
        return (chars / 2).coerceAtLeast(1L)
    }

    /**
     * 只折叠「倒数第二次 USER 消息之前」的工具结果：保留当前提问和紧邻的上一次提问的完整结果。
     * 仅修改内存里的请求副本，不触碰数据库、UI 或 assistant 的 toolCallsJson。
     */
    private fun foldEarlierToolResults(messages: List<ChatMessage>): List<ChatMessage> {
        val userIndexes = messages.indices.filter { messages[it].role == ChatRole.USER }
        if (userIndexes.size < 2) return messages
        val cutoff = userIndexes[userIndexes.size - 2]
        val callsById = HashMap<String, ToolCall>()
        messages.forEach { message -> message.toolCalls.forEach { callsById[it.id] = it } }
        var changed = false
        val folded = messages.mapIndexed { index, message ->
            if (index >= cutoff || message.role != ChatRole.TOOL || message.toolCallId == null) {
                message
            } else {
                val summary = summarizeToolResult(callsById[message.toolCallId], message.content)
                if (summary.length >= message.content.length) {
                    message
                } else {
                    changed = true
                    message.copy(content = summary)
                }
            }
        }
        return if (changed) folded else messages
    }

    private fun summarizeToolResult(tool: ToolCall?, content: String): String {
        val name = tool?.name ?: "工具"
        val args = tool?.arguments?.takeIf { it.isNotBlank() }?.let { truncate(it, 160) } ?: "{}"
        val json = runCatching { AiJson.parseToJsonElement(content) as? JsonObject }.getOrNull()
        val details = mutableListOf<String>()
        if (json != null) {
            (json["status"] as? JsonPrimitive)?.contentOrNull?.let { details += "状态 $it" }
            ((json["count"] as? JsonObject)?.get("value") as? JsonPrimitive)?.intOrNull
                ?.let { details += "命中 $it 次" }
            val scope = json["scope"] as? JsonObject
            val from = (scope?.get("from_chapter") as? JsonPrimitive)?.intOrNull
            val to = (scope?.get("to_chapter") as? JsonPrimitive)?.intOrNull
            if (from != null && to != null) details += "覆盖第 $from–$to 章"
            val error = json["error"] as? JsonObject
            if (error != null) {
                val code = (error["code"] as? JsonPrimitive)?.contentOrNull
                val message = (error["message"] as? JsonPrimitive)?.contentOrNull
                details += buildString {
                    append("失败")
                    if (!code.isNullOrBlank()) append(' ').append(code)
                    if (!message.isNullOrBlank()) append("：").append(message.take(80))
                }
            }
            val nextCursor = json["next_cursor"]
            if (nextCursor != null && nextCursor !is JsonNull) details += "有下一页游标"
        }
        if (details.isEmpty()) details += "返回约 ${content.length} 字符"
        return "[历史工具结果已折叠] $name($args)：${details.joinToString("，")}；完整结果见对话记录，如需明细请重新调用工具。"
    }

    private fun truncate(text: String, maxChars: Int): String =
        if (text.length <= maxChars) text else text.take(maxChars) + "…"

    private suspend fun persistAssistant(
        conversationId: Long,
        content: String,
        toolCalls: List<ToolCall>,
        reasoning: String = "",
        clientRoundId: String,
        usage: ChatUsageAccumulator? = null,
        relatedRoundIds: List<String> = emptyList()
    ): MessageEntity? {
        if (content.isBlank() && toolCalls.isEmpty()) return null
        val now = System.currentTimeMillis()
        val message = MessageEntity(
            conversationId = conversationId,
            role = ChatRole.ASSISTANT.wire,
            content = content,
            toolCallsJson = toolCalls.takeIf { it.isNotEmpty() }
                ?.let { AiJson.encodeToString(ListSerializer(ToolCall.serializer()), it) },
            // 空串存 null：界面据「是否为 null」决定整条思维链条要不要出现。
            reasoningContent = reasoning.takeIf(String::isNotBlank)?.take(MAX_REASONING_CHARS),
            createdAt = now,
            clientRoundId = clientRoundId,
            tokenUsage = usage?.totalTokens,
            inputTokens = usage?.inputTokens,
            outputTokens = usage?.outputTokens,
            generationTimeMs = usage?.elapsedMillis(),
            relatedRoundIdsJson = RelatedRoundIds.encode(relatedRoundIds)
        )
        val messageId = chatDao.insertMessage(message)
        chatDao.touchConversation(conversationId, now)
        return message.copy(id = messageId)
    }

    /**
     * 停止生成可能发生在一轮工具执行到一半：assistant 的调用已落库，部分结果还没有。
     * 各家协议都拒绝「有调用没结果」或「有结果没调用」的历史，这里补上中断说明、
     * 丢掉找不到调用的孤立结果，让会话还能继续。
     */
    internal fun pairToolResults(messages: List<ChatMessage>): List<ChatMessage> {
        val repaired = ArrayList<ChatMessage>(messages.size)
        var pending = LinkedHashSet<String>()
        fun flushPending() {
            pending.forEach { id -> repaired += ChatMessage(ChatRole.TOOL, INTERRUPTED_TOOL_RESULT, toolCallId = id) }
            pending = LinkedHashSet()
        }
        messages.forEach { message ->
            if (message.role == ChatRole.TOOL) {
                if (message.toolCallId != null && pending.remove(message.toolCallId)) repaired += message
                return@forEach
            }
            flushPending()
            repaired += message
            if (message.role == ChatRole.ASSISTANT) message.toolCalls.mapTo(pending) { it.id }
        }
        flushPending()
        return repaired
    }

    /**
     * §4.5 的对话窗口：只带最近约 [WINDOW_MESSAGES] 条进请求。
     * 窗口起点必须落在 user 消息上——从中间切开会产生没有对应调用的 tool 结果，
     * 各方言都会拒绝。找不到合适起点时宁可整段带上。
     */
    private fun windowStart(rest: List<ChatMessage>): Int {
        if (rest.size <= WINDOW_MESSAGES) return 0
        val desired = rest.size - WINDOW_MESSAGES
        for (i in desired downTo 0) if (rest[i].role == ChatRole.USER) return i
        for (i in desired + 1 until rest.size) if (rest[i].role == ChatRole.USER) return i
        return 0
    }

    private fun toChatMessage(entity: MessageEntity, compactWidgets: Boolean = false): ChatMessage = ChatMessage(
        role = ChatRole.fromWire(entity.role),
        content = contentWithAttachmentMarks(entity, compactWidgets),
        toolCalls = entity.toolCallsJson?.let { json ->
            runCatching {
                AiJson.decodeFromString(ListSerializer(ToolCall.serializer()), json)
            }.getOrNull()
        }.orEmpty(),
        toolCallId = entity.toolCallId
    )

    private fun isInteractiveReply(content: String): Boolean =
        com.mozhi.reader.ai.genui.GenUiDocument.mightContainDil(content) &&
            com.mozhi.reader.ai.genui.GenUiDocument.parse(content).isInteractive

    /**
     * 历史消息的附件降级为占位标记，避免每轮重发 base64。
     * 用户消息若带着发送时的界面状态摘要（uiContextJson），拼在正文前交给模型——只在组装请求时注入，
     * 聊天里看不到。较早的互动回复换成纯文字投影 + 一行占位说明。
     */
    private fun contentWithAttachmentMarks(entity: MessageEntity, compactWidgets: Boolean = false): String {
        val uiContext = if (entity.role == ChatRole.USER.wire) {
            com.mozhi.reader.ai.genui.GenUiStateDigest.decodeContext(entity.uiContextJson)
        } else null
        val body = if (compactWidgets && entity.role == ChatRole.ASSISTANT.wire && isInteractiveReply(entity.content)) {
            com.mozhi.reader.ai.genui.GenUiFallback.projectSource(entity.content) + "\n[此处原有互动卡片，已按文字概括]"
        } else {
            entity.content
        }
        val attachments = MessageAttachment.decode(entity.attachmentsJson)
        if (attachments.isEmpty()) return listOfNotNull(uiContext, body).filter(String::isNotBlank).joinToString("\n")
        val marks = attachments.joinToString(" ") { attachment ->
            if (attachment.type == MessageAttachment.TYPE_IMAGE) {
                "[图片]"
            } else {
                "[文件：${attachment.name ?: "附件"}]"
            }
        }
        return listOfNotNull(uiContext, marks, body).filter(String::isNotBlank).joinToString("\n")
    }

    /** 最新 user 轮：图片转 base64 part，文本文件内容并入 text part。 */
    private suspend fun hydrateParts(entity: MessageEntity): List<ChatPart> {
        val attachments = MessageAttachment.decode(entity.attachmentsJson)
        if (attachments.isEmpty()) return emptyList()
        val parts = mutableListOf<ChatPart>()
        attachments.filter { it.type == MessageAttachment.TYPE_IMAGE }.forEach { attachment ->
            attachmentStore.get().loadImageBase64(attachment)?.let { base64 ->
                parts += ChatPart.Image(base64 = base64, mimeType = attachment.mime)
            }
        }
        val fileTexts = attachments
            .filter { it.type == MessageAttachment.TYPE_TEXT_FILE }
            .mapNotNull { attachment ->
                attachmentStore.get().loadTextContent(attachment)?.let { text ->
                    "【附件 ${attachment.name ?: "文件"}】\n$text"
                }
            }
        val uiContext = com.mozhi.reader.ai.genui.GenUiStateDigest.decodeContext(entity.uiContextJson)
        val text = (listOfNotNull(uiContext) + fileTexts + entity.content).filter(String::isNotBlank).joinToString("\n\n")
        parts += ChatPart.Text(text.ifBlank { entity.content })
        return parts
    }

    private companion object {
        const val MAX_ROUNDS = 8
        const val NO_TOOLS_NEEDED = "no_tools_needed"
        val NO_TOOLS_NEEDED_SPEC = ToolSpec(
            name = NO_TOOLS_NEEDED,
            description = "现有信息已足够回答、无需再调用任何工具时调用本工具；不要输出文字回答。",
            parameters = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {}
            }
        )
        const val PLANNER_FALLBACK_INSTRUCTION =
            "你只负责决定是否调用工具收集回答用户问题所需的资料，不要输出面向用户的回答；无需工具时调用 no_tools_needed 结束。"
        const val INTERRUPTED_TOOL_RESULT = "（这次工具调用被中断，没有结果）"
        const val DETACHED_MAX_ROUNDS = 3
        const val WINDOW_MESSAGES = 20
        const val MAX_LOCAL_TOOL_RETRIES = 1
        const val LOCAL_TOOL_RETRY_DELAY_MS = 300L
        val RETRYABLE_TOOL_FAILURES = setOf(
            "READ_FAILED", "EXECUTION_FAILED", "RESOURCE_LIMIT",
            "WEB_SEARCH_FAILED", "WEB_SCRAPE_FAILED", "MEMORY_QUERY_FAILED", "EMBEDDING_FAILED"
        )
        /** 历史里保留原始界面源码的互动回复条数；更早的换成纯文字投影。 */
        const val KEEP_RAW_WIDGET_REPLIES = 2
        const val MAX_TOOL_STATUS_CHARS = 120
        /** 「过程」卡展开后显示的结果预览上限；只进内存与界面，不进日志。 */
        const val MAX_TOOL_PREVIEW_CHARS = 600
        /** 思维链落库上限：它只服务展示，没必要为一次长推理撑大消息表。 */
        const val MAX_REASONING_CHARS = 20_000
    }
}
