package com.mozhi.reader.ai.memory

import com.mozhi.reader.ai.client.AiClientException
import com.mozhi.reader.ai.client.AiClientFactory
import com.mozhi.reader.ai.client.ChatMessage
import com.mozhi.reader.ai.client.ChatRole
import com.mozhi.reader.ai.prompt.SystemPromptResolver
import com.mozhi.reader.core.database.dao.ChatDao
import com.mozhi.reader.core.diag.trace.ApiTraceContext
import com.mozhi.reader.core.diag.trace.TracePolicy
import com.mozhi.reader.core.diag.trace.TracePurpose
import com.mozhi.reader.core.database.entity.ModelRole
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * 会话前情提要（Memory 2.0 批次 A）。补的是「已滑出 20 条历史窗口、又没攒够 30 条去
 * 固化」那段消息造成的上下文裂缝——用户会直接体感为「聊到一半突然不记得开头了」。
 *
 * 三条纪律：
 * - 提要只在组装请求时以 system 块注入，**从不作为消息落库**（同 systemPrompt 覆写）；
 * - 生成是异步增益，不阻塞当轮发送，这轮没赶上下轮自然会用上；
 * - CHEAP 没配置或调用失败一律静默降级为「只带 20 条」，也就是改动前的行为。
 */
@Singleton
class RollingSummarizer @Inject constructor(
    private val chatDao: ChatDao,
    private val clientFactory: dagger.Lazy<AiClientFactory>,
    private val promptResolver: SystemPromptResolver
) {
    /**
     * 为 [conversationId] 推进一次提要。返回 true 表示提要有更新（调用方可据此决定是否重取）。
     */
    suspend fun refresh(conversationId: Long): Boolean {
        val conversation = chatDao.getConversation(conversationId) ?: return false
        // 固化水位之前的消息已是长期记忆；提要水位必须跟上，否则提要会重复讲已固化的内容。
        RollingSummaryPlanner.watermarkAfterConsolidation(
            consolidatedThrough = conversation.memoryConsolidatedThroughMessageId,
            summarizedThrough = conversation.summarizedThroughMessageId
        )?.let { advanced ->
            chatDao.updateRollingSummary(conversationId, conversation.rollingSummary, advanced)
        }

        val refreshed = chatDao.getConversation(conversationId) ?: return false
        val work = RollingSummaryPlanner.plan(
            messages = chatDao.getMessages(conversationId),
            consolidatedThrough = refreshed.memoryConsolidatedThroughMessageId,
            summarizedThrough = refreshed.summarizedThroughMessageId
        ) ?: return false

        val resolved = try {
            clientFactory.get().forRole(ModelRole.CHEAP)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (error.isConfigurationIssue()) return false
            throw error
        }

        val trace = if (TracePolicy.isCompanionType(refreshed.type)) {
            ApiTraceContext(
                conversationId = conversationId,
                purpose = TracePurpose.ROLLING_SUMMARY,
                callSite = "RollingSummarizer"
            )
        } else {
            null
        }
        val summary = try {
            resolved.client.chat(
                messages = listOf(
                    ChatMessage(ChatRole.SYSTEM, promptResolver.render("companion.rollingSummary")),
                    ChatMessage(ChatRole.USER, userPrompt(refreshed.rollingSummary, work))
                ),
                options = resolved.options.copy(trace = trace)
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // 提要是增益项：失败就保持原样，下一轮再试。
            return false
        }

        val cleaned = clean(summary)
        if (cleaned.isBlank()) return false
        chatDao.updateRollingSummary(conversationId, cleaned, work.throughMessageId)
        return true
    }

    /** 组装到系统提示词里的块；没有提要时返回 null。 */
    fun block(rollingSummary: String): String? = rollingSummary
        .takeIf(String::isNotBlank)
        ?.let { "【前情提要】本次对话更早的内容（由你自己记录，不必复述）：\n$it" }

    private fun clean(raw: String): String = raw
        .trim()
        .removePrefix("```")
        .removeSuffix("```")
        .trim()
        .take(RollingSummaryPlanner.MAX_SUMMARY_CHARS)

    private fun userPrompt(previous: String, work: RollingSummaryWork): String = buildString {
        if (previous.isNotBlank()) {
            append("已有的前情提要：\n").append(previous).append("\n\n")
            append("以下是这之后新滑出对话窗口的内容，请把两者合并改写成一段新的提要：\n")
        } else {
            append("以下是滑出对话窗口的内容，请写成一段提要：\n")
        }
        append(RollingSummaryPlanner.transcript(work))
    }

    private fun Throwable.isConfigurationIssue(): Boolean =
        this is AiClientException.NotConfigured ||
            this is AiClientException.MissingKey ||
            this is AiClientException.InvalidKey ||
            this is AiClientException.Unsupported ||
            this is IllegalArgumentException
}
