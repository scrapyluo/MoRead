package com.mozhi.reader.ai.agent

import com.mozhi.reader.ai.client.AiClientException
import com.mozhi.reader.ai.client.AiClientFactory
import com.mozhi.reader.ai.client.AiJson
import com.mozhi.reader.ai.client.ChatApiClient
import com.mozhi.reader.ai.client.ChatDelta
import com.mozhi.reader.ai.client.ChatMessage
import com.mozhi.reader.ai.client.ChatOptions
import com.mozhi.reader.ai.client.ChatRole
import com.mozhi.reader.ai.client.ResolvedChatClient
import com.mozhi.reader.ai.client.ToolCall
import com.mozhi.reader.ai.client.ToolSpec
import com.mozhi.reader.core.database.dao.ChatDao
import com.mozhi.reader.core.database.entity.AiProviderEntity
import com.mozhi.reader.core.database.entity.AiProviderType
import com.mozhi.reader.core.database.entity.ConversationEntity
import com.mozhi.reader.core.database.entity.MessageEntity
import com.mozhi.reader.core.database.entity.ModelRole
import com.mozhi.reader.core.usage.RelatedRoundIds
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import com.mozhi.reader.ai.memory.RollingSummarizer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTest {

    @Test fun providerUsageIsPersistedWithTheCompletedReply() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "hello"))
        val events = loop(dao).runWith(1, emptyList()) {
            AgentLoop.Streamer { _, _ -> flowOf(ChatDelta.Text("hello"), ChatDelta.Usage(150, 20, 170)) }
        }.toList()
        val saved = dao.messages.last()
        assertEquals(150L, saved.inputTokens)
        assertEquals(20L, saved.outputTokens)
        assertEquals(170, saved.tokenUsage)
        assertTrue(saved.generationTimeMs!! > 0)
        assertEquals(saved, events.filterIsInstance<AgentEvent.RoundCommitted>().single().message)
    }

    private class FakeChatDao(seed: List<MessageEntity>) : ChatDao {
        val messages = seed.toMutableList()
        private var nextId = seed.size + 1L
        var onInsert: (MessageEntity) -> Unit = {}
        override suspend fun getStorageOwners(): List<com.mozhi.reader.core.database.dao.ConversationStorageOwner> = emptyList()
        override suspend fun getConversationIdsForBook(bookId: Long): List<Long> = emptyList()
        override suspend fun getAllConversationIds(): List<Long> = messages.map { it.conversationId }.distinct()
        override fun observeLibraryConversations(): Flow<List<ConversationEntity>> = flowOf(emptyList())
        override suspend fun getLibraryConversations(): List<ConversationEntity> = emptyList()
        override fun observeLocalCompanionConversations(): Flow<List<com.mozhi.reader.core.database.dao.LocalCompanionConversationRow>> = flowOf(emptyList())
        override fun observeCompletedCompanionRounds(): Flow<List<com.mozhi.reader.core.database.dao.CompletedCompanionRound>> = flowOf(emptyList())
        override fun observeCompanionUsage(): Flow<List<com.mozhi.reader.core.database.dao.CompanionUsageRow>> = flowOf(emptyList())
        override fun observeCompanionWords(): Flow<List<com.mozhi.reader.core.database.dao.CompanionWordsRow>> = flowOf(emptyList())
        override suspend fun updateLibraryScopes(conversationId: Long, scopes: String) = Unit
        override suspend fun updateLibraryTurnBooks(conversationId: Long, userRoundId: String, bookIds: String) = Unit
        override suspend fun updateUserRoundId(messageId: Long, roundId: String) = Unit

        override suspend fun insertConversation(conversation: ConversationEntity): Long = 1
        override suspend fun getConversation(conversationId: Long): ConversationEntity? = null
        override suspend fun getLatestConversation(
            bookId: Long,
            personaId: Long,
            type: String
        ): ConversationEntity? = null
        override fun observeConversations(bookId: Long): Flow<List<ConversationEntity>> =
            flowOf(emptyList())
        override fun observeConversations(
            bookId: Long,
            personaId: Long,
            type: String
        ): Flow<List<ConversationEntity>> = flowOf(emptyList())
        override suspend fun updateConversationTitle(
            conversationId: Long,
            title: String,
            updatedAt: Long
        ) = Unit
        override suspend fun touchConversation(conversationId: Long, updatedAt: Long) = Unit
        override suspend fun updateRollingSummary(
            conversationId: Long,
            summary: String,
            messageId: Long
        ) = Unit
        override suspend fun clearRollingSummary(conversationId: Long) = Unit

        override suspend fun deleteConversation(conversationId: Long) = Unit
        override suspend fun insertMessage(message: MessageEntity): Long {
            onInsert(message)
            messages.add(message.copy(id = nextId))
            return nextId++
        }

        override fun observeMessages(conversationId: Long): Flow<List<MessageEntity>> =
            flowOf(messages)

        override fun observeUserMessageCount(): Flow<Int> =
            flowOf(messages.count { it.role == "user" })

        override suspend fun getMessages(conversationId: Long): List<MessageEntity> = messages
        override suspend fun getMessage(messageId: Long): MessageEntity? =
            messages.firstOrNull { it.id == messageId }
        override suspend fun updateMessageContent(
            messageId: Long,
            content: String,
            editedAt: Long
        ) = Unit
        override suspend fun updateUiState(messageId: Long, stateJson: String?) = Unit
        override suspend fun updateRelatedRoundIds(messageId: Long, roundIdsJson: String?) {
            val index = messages.indexOfFirst { it.id == messageId }
            if (index >= 0) messages[index] = messages[index].copy(relatedRoundIdsJson = roundIdsJson)
        }
        override suspend fun deleteMessage(messageId: Long) = Unit
        override suspend fun deleteMessagesAfter(conversationId: Long, messageId: Long) = Unit
        override suspend fun deleteMessageRange(
            conversationId: Long,
            fromMessageId: Long,
            untilMessageId: Long
        ) = Unit
        override suspend fun resetMemoryConsolidationWatermark(
            conversationId: Long,
            updatedAt: Long
        ) = Unit

        override suspend fun advanceMemoryConsolidationWatermark(
            conversationId: Long,
            messageId: Long
        ) = Unit
    }

    @Test
    fun `round identity exists at insert before committed event delivery`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "hello"))
        var startedId: String? = null
        var committed = false
        dao.onInsert = { message ->
            if (message.role == "assistant") {
                assertTrue(!committed)
                assertEquals(startedId, message.clientRoundId)
                assertTrue(!message.clientRoundId.isNullOrBlank())
            }
        }
        loop(dao).runWith(1, emptyList()) {
            AgentLoop.Streamer { _, _ -> flowOf(ChatDelta.Text("reply")) }
        }.collect { event ->
            when (event) {
                is AgentEvent.RoundStarted -> startedId = event.roundId
                is AgentEvent.RoundCommitted -> committed = true
                else -> Unit
            }
        }
        assertTrue(committed)
    }

    @Test fun `frozen scope is checked before network and again before persistence`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "比较两本书"))
        var checks = 0
        var calls = 0
        val result = runCatching {
            loop(dao).runWith(1L, emptyList(), validateContext = {
                checks++
                check(checks < 2) { "source changed" }
            }) {
                AgentLoop.Streamer { _, _ -> calls++; flowOf(ChatDelta.Text("本次回复")) }
            }.toList()
        }
        assertTrue(result.isFailure)
        assertEquals(1, calls)
        assertEquals(2, checks)
        assertTrue(dao.messages.none { it.role == "assistant" })

        val blocked = runCatching {
            loop(dao).runWith(1L, emptyList(), validateContext = { error("scope narrowed") }) {
                AgentLoop.Streamer { _, _ -> calls++; flowOf(ChatDelta.Text("must not send")) }
            }.toList()
        }
        assertTrue(blocked.isFailure)
        assertEquals(1, calls)
    }

    private class EchoTool(private val reply: ToolResult) : AgentTool {
        constructor(reply: String) : this(ToolResult.Success(reply))
        var invocations = 0
            private set
        override val displayName: String = "查询测试"
        override val spec: ToolSpec = ToolSpec(
            name = "echo_tool",
            description = "test",
            parameters = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {}
            }
        )

        override suspend fun execute(arguments: JsonObject): ToolResult {
            invocations++
            return reply
        }
    }

    private fun seed(vararg turns: Pair<ChatRole, String>): List<MessageEntity> =
        turns.mapIndexed { index, (role, content) ->
            MessageEntity(
                id = index + 1L,
                conversationId = 1,
                role = role.wire,
                content = content,
                createdAt = index.toLong()
            )
        }

    private fun loop(dao: ChatDao) =
        AgentLoop(
            dao,
            clientFactory = dagger.Lazy { error("runWith never resolves the factory") },
            attachmentStore = dagger.Lazy { error("no attachments in these tests") },
            // 这些用例的会话都没有前情提要，摘要器只会被问一次 block("")。
            rollingSummarizer = dagger.Lazy {
                RollingSummarizer(dao, dagger.Lazy { error("summariser never calls the factory here") }, com.mozhi.reader.ai.prompt.SystemPromptResolver.DEFAULT)
            },
            toolExecutor = AgentToolExecutor { }
        )

    private fun loopWithFactory(dao: ChatDao, factory: AiClientFactory) =
        AgentLoop(
            dao,
            clientFactory = dagger.Lazy { factory },
            attachmentStore = dagger.Lazy { error("no attachments in these tests") },
            rollingSummarizer = dagger.Lazy {
                RollingSummarizer(dao, dagger.Lazy { error("summariser never calls the factory here") }, com.mozhi.reader.ai.prompt.SystemPromptResolver.DEFAULT)
            },
            toolExecutor = AgentToolExecutor { }
        )

    private class FakeChatClient(
        private val deltas: () -> List<ChatDelta>
    ) : ChatApiClient {
        var calls = 0
            private set
        val seenMessages = ArrayList<List<ChatMessage>>()
        val seenTools = ArrayList<List<ToolSpec>>()
        override fun chatStream(
            messages: List<ChatMessage>,
            tools: List<ToolSpec>,
            options: ChatOptions
        ): Flow<ChatDelta> = flow {
            calls++
            seenMessages += messages
            seenTools += tools
            deltas().forEach { emit(it) }
        }

        override suspend fun chat(messages: List<ChatMessage>, options: ChatOptions): String = error("unused")
        override suspend fun embed(texts: List<String>): List<FloatArray> = error("unused")
    }

    @Test
    fun `typed tool outcomes are identical in persistent and detached rounds`() = runTest {
        val outcomes = listOf(
            ToolResult.Success("原文：无法确定，尚未配置。"),
            ToolResult.Success("部分扫描结果", partial = true),
            ToolResult.Failure("INVALID_REFERENCE", "source_ref 无效或已过期"),
            ToolResult.Failure("INVALID_ARGUMENT", "{\"status\":\"error\"}"),
            ToolResult.Failure("WRITE_FAILED", "Could not save annotation")
        )
        outcomes.forEach { outcome ->
            listOf(false, true).forEach { detached ->
                val dao = FakeChatDao(seed(ChatRole.USER to "test"))
                val modelResults = mutableListOf<String>()
                var round = 0
                val resolve = {
                    AgentLoop.Streamer { messages, _ ->
                        if (round++ == 0) {
                            flowOf(ChatDelta.ToolCalls(listOf(ToolCall("typed", "echo_tool", "{}"))))
                        } else {
                            modelResults += messages.last().content
                            flowOf(ChatDelta.Text("done"))
                        }
                    }
                }
                val events = if (detached) {
                    loop(dao).runDetachedWith(listOf(ChatMessage(ChatRole.USER, "test")),
                        listOf(EchoTool(outcome)), maxRounds = 2, resolve = resolve).toList()
                } else {
                    loop(dao).runWith(1L, listOf(EchoTool(outcome)), maxRounds = 2, resolve = resolve).toList()
                }
                val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
                assertEquals(outcome is ToolResult.Success, finished.succeeded)
                assertEquals(outcome.content, modelResults.single())
                assertEquals(outcome.content, finished.resultPreview)
                if (outcome is ToolResult.Success && outcome.partial) assertEquals("部分完成", finished.detail)
                assertEquals(if (detached) 0 else 1, dao.messages.count { it.role == ChatRole.TOOL.wire })
            }
        }
    }

    @Test
    fun `plain reply streams text and persists once`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.SYSTEM to "s", ChatRole.USER to "你好"))
        val events = loop(dao).runWith(1, emptyList()) {
            AgentLoop.Streamer { _, _ -> flowOf(ChatDelta.Text("你"), ChatDelta.Text("好")) }
        }.toList()
        val started = events[0] as AgentEvent.RoundStarted
        assertTrue(started.roundId.isNotBlank())
        assertEquals(AgentEvent.Text("你"), events[1])
        assertEquals(AgentEvent.Text("好"), events[2])
        val committed = events[3] as AgentEvent.RoundCommitted
        assertEquals(started.roundId, committed.message.clientRoundId)
        assertEquals(started.roundId, dao.messages.last().clientRoundId)
        val persisted = dao.messages.last()
        assertEquals(ChatRole.ASSISTANT.wire, persisted.role)
        assertEquals("你好", persisted.content)
    }

    @Test
    fun `tool round executes, persists plumbing, and feeds the next round`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "进度如何"))
        val tool = EchoTool("已读到第 3 章")
        var round = 0
        val seenHistories = ArrayList<List<ChatMessage>>()
        val events = loop(dao).runWith(1, listOf(tool)) {
            AgentLoop.Streamer { messages, _ ->
                seenHistories.add(messages)
                round++
                if (round == 1) {
                    flowOf(ChatDelta.ToolCalls(listOf(ToolCall("call_1", "echo_tool", "{}"))))
                } else {
                    flowOf(ChatDelta.Text("你读到第 3 章了"))
                }
            }
        }.toList()

        assertEquals(1, tool.invocations)
        assertTrue(
            events.contains(
                AgentEvent.ToolRun("call_1", "echo_tool", "查询测试")
            )
        )
        assertTrue(
            events.contains(
                AgentEvent.ToolFinished(
                    "call_1",
                    "echo_tool",
                    "查询测试",
                    succeeded = true,
                    detail = "已完成",
                    // 「过程」卡展开后要能看到工具到底返回了什么，成功时也给预览。
                    resultPreview = "已读到第 3 章"
                )
            )
        )
        assertTrue(events.contains(AgentEvent.Text("你读到第 3 章了")))
        // Round 2 history replays the tool call and its result.
        val secondHistory = seenHistories[1]
        assertEquals(ChatRole.ASSISTANT, secondHistory[1].role)
        assertEquals("echo_tool", secondHistory[1].toolCalls.single().name)
        assertEquals(ChatRole.TOOL, secondHistory[2].role)
        assertEquals("已读到第 3 章", secondHistory[2].content)
        assertEquals("call_1", secondHistory[2].toolCallId)
        // Persisted rows mirror that plumbing.
        val roles = dao.messages.map { it.role }
        assertEquals(listOf("user", "assistant", "tool", "assistant"), roles)
    }

    @Test
    fun `tool model runs tool rounds while main model only answers`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.SYSTEM to "main-system", ChatRole.USER to "问题"))
        val tool = EchoTool("工具结果")
        val plannerRequests = ArrayList<List<ChatMessage>>()
        val plannerSpecs = ArrayList<List<ToolSpec>>()
        val mainRequests = ArrayList<List<ChatMessage>>()
        val mainSpecs = ArrayList<List<ToolSpec>>()
        var plannerRound = 0
        val planner = AgentLoop.Streamer { messages, specs ->
            plannerRequests += messages
            plannerSpecs += specs
            plannerRound++
            when (plannerRound) {
                1 -> flowOf(
                    ChatDelta.Text("planner draft"),
                    ChatDelta.ToolCalls(listOf(ToolCall("call_1", "echo_tool", "{}")))
                )
                else -> flowOf(
                    ChatDelta.Text("无需工具"),
                    ChatDelta.ToolCalls(listOf(ToolCall("stop_1", "no_tools_needed", "{}")))
                )
            }
        }
        val main = AgentLoop.Streamer { messages, specs ->
            mainRequests += messages
            mainSpecs += specs
            flowOf(ChatDelta.Text("主回答"))
        }

        val events = loop(dao).runWithStreamers(
            conversationId = 1,
            tools = listOf(tool),
            systemPrompt = "main-system",
            toolSystemPrompt = "planner-system",
            maxRounds = 5,
            mainStreamer = main,
            plannerStreamer = planner
        ).toList()

        assertEquals(1, tool.invocations)
        assertEquals(2, plannerRequests.size)
        assertEquals("planner-system", plannerRequests.first().first().content)
        assertTrue(plannerSpecs.first().any { it.name == "no_tools_needed" })
        assertTrue(plannerSpecs.first().any { it.name == "echo_tool" })
        assertEquals(1, mainRequests.size)
        assertEquals("main-system", mainRequests.first().first().content)
        assertTrue(mainSpecs.single().none { it.name == "no_tools_needed" })
        assertTrue(mainSpecs.single().any { it.name == "echo_tool" })
        val texts = events.filterIsInstance<AgentEvent.Text>().map { it.text }
        assertEquals(listOf("主回答"), texts)
        val mainHistory = mainRequests.single()
        assertTrue(mainHistory.any { it.role == ChatRole.ASSISTANT && it.toolCalls.any { c -> c.name == "echo_tool" } })
        assertTrue(mainHistory.any { it.role == ChatRole.TOOL && it.content == "工具结果" })
        // 终止工具不落库；工具模型的文字不落库。
        assertTrue(dao.messages.none { it.toolCallsJson?.contains("no_tools_needed") == true })
        assertTrue(dao.messages.none { it.content.contains("planner draft") || it.content.contains("无需工具") })
        assertEquals("主回答", dao.messages.last().content)
        // 没有落库消息的 no_tools_needed 规划轮（第 2 轮）挂到本回合已落库的工具轮消息上。
        val roundIds = events.filterIsInstance<AgentEvent.RoundStarted>().map { it.roundId }
        assertEquals(3, roundIds.size)
        val toolMessage = dao.messages.first { it.role == "assistant" && it.toolCallsJson != null }
        assertEquals(listOf(roundIds[1]), RelatedRoundIds.decode(toolMessage.relatedRoundIdsJson))
        assertNull(dao.messages.last().relatedRoundIdsJson)
    }

    @Test
    fun `planner no_tools_needed on the first round attaches usage to the answer message`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.SYSTEM to "main-system", ChatRole.USER to "你好"))
        val main = AgentLoop.Streamer { _, _ -> flowOf(ChatDelta.Text("主回答")) }
        val planner = AgentLoop.Streamer { _, _ ->
            flowOf(ChatDelta.ToolCalls(listOf(ToolCall("s1", "no_tools_needed", "{}"))))
        }
        val events = loop(dao).runWithStreamers(
            conversationId = 1,
            tools = listOf(EchoTool("x")),
            systemPrompt = "main-system",
            toolSystemPrompt = "planner-system",
            maxRounds = 4,
            mainStreamer = main,
            plannerStreamer = planner
        ).toList()

        val roundIds = events.filterIsInstance<AgentEvent.RoundStarted>().map { it.roundId }
        assertEquals(2, roundIds.size)
        val answer = dao.messages.last()
        assertEquals("主回答", answer.content)
        assertEquals(listOf(roundIds[0]), RelatedRoundIds.decode(answer.relatedRoundIdsJson))
        assertTrue(dao.messages.none { it.toolCallsJson?.contains("no_tools_needed") == true })
    }

    @Test
    fun `tool model text without tool calls is discarded and main answers without tools when disabled`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.SYSTEM to "main-system", ChatRole.USER to "你好"))
        val mainSpecs = ArrayList<List<ToolSpec>>()
        val main = AgentLoop.Streamer { _, specs ->
            mainSpecs += specs
            flowOf(ChatDelta.Text("主回答"))
        }
        val planner = AgentLoop.Streamer { _, _ -> flowOf(ChatDelta.Text("便宜模型直接回答")) }
        val events = loop(dao).runWithStreamers(
            conversationId = 1,
            tools = listOf(EchoTool("x")),
            systemPrompt = "main-system",
            toolSystemPrompt = "planner-system",
            keepToolsForAnswer = false,
            maxRounds = 3,
            mainStreamer = main,
            plannerStreamer = planner
        ).toList()

        assertEquals(listOf("主回答"), events.filterIsInstance<AgentEvent.Text>().map { it.text })
        assertTrue(mainSpecs.single().isEmpty())
        assertTrue(dao.messages.none { it.content.contains("便宜模型") })
        assertEquals("主回答", dao.messages.last().content)
    }

    @Test
    fun `main answer round can still call tools when enabled`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.SYSTEM to "main-system", ChatRole.USER to "问题"))
        val tool = EchoTool("补查结果")
        val mainSpecs = ArrayList<List<ToolSpec>>()
        var mainRound = 0
        val main = AgentLoop.Streamer { _, specs ->
            mainSpecs += specs
            mainRound++
            if (mainRound == 1) {
                flowOf(ChatDelta.ToolCalls(listOf(ToolCall("m1", "echo_tool", "{}"))))
            } else {
                flowOf(ChatDelta.Text("最终回答"))
            }
        }
        val planner = AgentLoop.Streamer { _, _ ->
            flowOf(ChatDelta.ToolCalls(listOf(ToolCall("s1", "no_tools_needed", "{}"))))
        }
        val events = loop(dao).runWithStreamers(
            conversationId = 1,
            tools = listOf(tool),
            systemPrompt = "main-system",
            toolSystemPrompt = "planner-system",
            keepToolsForAnswer = true,
            maxRounds = 5,
            mainStreamer = main,
            plannerStreamer = planner
        ).toList()

        assertEquals(1, tool.invocations)
        assertEquals(2, mainSpecs.size)
        assertTrue(mainSpecs.first().any { it.name == "echo_tool" })
        assertEquals(listOf("最终回答"), events.filterIsInstance<AgentEvent.Text>().map { it.text })
    }

    @Test
    fun `answer round without tools reports notice instead of executing tools`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "问题"))
        val tool = EchoTool("不应执行")
        val main = AgentLoop.Streamer { _, _ ->
            flowOf(ChatDelta.ToolCalls(listOf(ToolCall("m1", "echo_tool", "{}"))))
        }
        val planner = AgentLoop.Streamer { _, _ ->
            flowOf(ChatDelta.ToolCalls(listOf(ToolCall("s1", "no_tools_needed", "{}"))))
        }
        loop(dao).runWithStreamers(
            conversationId = 1,
            tools = listOf(tool),
            systemPrompt = "main-system",
            toolSystemPrompt = "planner-system",
            keepToolsForAnswer = false,
            maxRounds = 4,
            mainStreamer = main,
            plannerStreamer = planner
        ).toList()

        assertEquals(0, tool.invocations)
        assertTrue(dao.messages.last().content.contains("本轮回答不提供工具"))
    }

    @Test
    fun `tool model never consumes the final answer round`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "问题"))
        val tool = EchoTool("结果")
        var plannerRound = 0
        val planner = AgentLoop.Streamer { _, _ ->
            plannerRound++
            flowOf(ChatDelta.ToolCalls(listOf(ToolCall("p$plannerRound", "echo_tool", "{}"))))
        }
        val mainSpecs = ArrayList<List<ToolSpec>>()
        val main = AgentLoop.Streamer { _, specs ->
            mainSpecs += specs
            flowOf(ChatDelta.Text("主回答"))
        }
        loop(dao).runWithStreamers(
            conversationId = 1,
            tools = listOf(tool),
            systemPrompt = "main-system",
            toolSystemPrompt = "planner-system",
            maxRounds = 2,
            mainStreamer = main,
            plannerStreamer = planner
        ).toList()

        assertEquals(1, plannerRound)
        assertEquals(1, tool.invocations)
        assertTrue(mainSpecs.single().isEmpty())
        assertEquals("主回答", dao.messages.last().content)
    }

    @Test
    fun `unassigned tool model keeps the single-model flow`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "你好"))
        val mainClient = FakeChatClient { listOf(ChatDelta.Text("主回答")) }
        val factory = mockk<AiClientFactory>()
        val provider = AiProviderEntity(1, "P", "https://example.invalid", "key", AiProviderType.CHAT, createdAt = 0)
        coEvery { factory.forRole(ModelRole.CHAT) } returns ResolvedChatClient(mainClient, ChatOptions.Default, provider, "main-model")
        coEvery { factory.forRole(ModelRole.COMPANION_TOOLS) } throws AiClientException.NotConfigured("伴读工具模型")
        val events = loopWithFactory(dao, factory).run(
            conversationId = 1,
            tools = emptyList(),
            systemPrompt = "main-system",
            toolModelRole = ModelRole.COMPANION_TOOLS,
            toolSystemPrompt = "planner-system"
        ).toList()

        assertEquals(1, mainClient.calls)
        assertEquals("main-system", mainClient.seenMessages.single().first().content)
        assertEquals(listOf("主回答"), events.filterIsInstance<AgentEvent.Text>().map { it.text })
    }

    @Test
    fun `tool model equal to main model is skipped`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "你好"))
        val mainClient = FakeChatClient { listOf(ChatDelta.Text("主回答")) }
        val toolClient = FakeChatClient { listOf(ChatDelta.Text("不应调用")) }
        val factory = mockk<AiClientFactory>()
        val provider = AiProviderEntity(1, "P", "https://example.invalid", "key", AiProviderType.CHAT, createdAt = 0)
        coEvery { factory.forRole(ModelRole.CHAT) } returns ResolvedChatClient(mainClient, ChatOptions.Default, provider, "same-model")
        coEvery { factory.forRole(ModelRole.COMPANION_TOOLS) } returns ResolvedChatClient(toolClient, ChatOptions.Default, provider, "same-model")
        loopWithFactory(dao, factory).run(
            conversationId = 1,
            tools = emptyList(),
            systemPrompt = "main-system",
            toolModelRole = ModelRole.COMPANION_TOOLS,
            toolSystemPrompt = "planner-system"
        ).toList()

        assertEquals(1, mainClient.calls)
        assertEquals(0, toolClient.calls)
    }

    @Test
    fun `distinct tool model is used for tool rounds only`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "问题"))
        val mainClient = FakeChatClient { listOf(ChatDelta.Text("主回答")) }
        val toolClient = FakeChatClient {
            listOf(ChatDelta.ToolCalls(listOf(ToolCall("s1", "no_tools_needed", "{}"))))
        }
        val factory = mockk<AiClientFactory>()
        val provider = AiProviderEntity(1, "P", "https://example.invalid", "key", AiProviderType.CHAT, createdAt = 0)
        coEvery { factory.forRole(ModelRole.CHAT) } returns ResolvedChatClient(mainClient, ChatOptions.Default, provider, "main-model")
        coEvery { factory.forRole(ModelRole.COMPANION_TOOLS) } returns ResolvedChatClient(toolClient, ChatOptions.Default, provider, "tool-model")
        loopWithFactory(dao, factory).run(
            conversationId = 1,
            tools = emptyList(),
            systemPrompt = "main-system",
            toolModelRole = ModelRole.COMPANION_TOOLS,
            toolSystemPrompt = "planner-system"
        ).toList()

        assertEquals(1, toolClient.calls)
        assertEquals(1, mainClient.calls)
        assertEquals("planner-system", toolClient.seenMessages.single().first().content)
        assertEquals("main-system", mainClient.seenMessages.single().first().content)
    }

    @Test
    fun `tool signatures survive persistence and loading a new agent loop`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "进度如何"))
        val tool = EchoTool("已读到第 3 章")
        val signedCall = ToolCall(
            id = "call_1",
            name = "echo_tool",
            arguments = "{}",
            thoughtSignature = "native-signature",
            extraContent = AiJson.parseToJsonElement(
                """{"google":{"thought_signature":"compatible-signature"}}"""
            ).jsonObject,
            reasoningDetails = listOf(AiJson.parseToJsonElement(
                """{"type":"reasoning.encrypted","data":"router-signature","id":"call_1","format":"google-gemini-v1","index":0}"""
            ).jsonObject)
        )
        var round = 0
        loop(dao).runWith(1, listOf(tool)) {
            AgentLoop.Streamer { messages, _ ->
                if (round++ == 0) {
                    flowOf(ChatDelta.ToolCalls(listOf(signedCall)))
                } else {
                    assertEquals(signedCall, messages.flatMap { it.toolCalls }.single())
                    flowOf(ChatDelta.Text("你读到第 3 章了"))
                }
            }
        }.toList()
        val persisted = dao.messages.single { !it.toolCallsJson.isNullOrBlank() }
        assertEquals(
            listOf(signedCall),
            AiJson.decodeFromString(ListSerializer(ToolCall.serializer()), persisted.toolCallsJson!!)
        )
        dao.insertMessage(MessageEntity(conversationId = 1, role = "user", content = "继续", createdAt = 10))
        var reloaded = false
        loop(dao).runWith(1, listOf(tool)) {
            AgentLoop.Streamer { messages, _ ->
                assertEquals(signedCall, messages.flatMap { it.toolCalls }.single())
                reloaded = true
                flowOf(ChatDelta.Text("继续阅读吧"))
            }
        }.toList()
        assertTrue(reloaded)
    }

    @Test
    fun `tool preface commits before tool activity and next round starts separately`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "搜搜今天新闻"))
        val tool = EchoTool("搜索结果")
        var round = 0

        val events = loop(dao).runWith(1, listOf(tool)) {
            AgentLoop.Streamer { _, _ ->
                round++
                if (round == 1) {
                    flowOf(
                        ChatDelta.Text("我来查一下。"),
                        ChatDelta.ToolCalls(listOf(ToolCall("call_1", "echo_tool", "{}")))
                    )
                } else {
                    flowOf(ChatDelta.Text("今天的新闻如下。"))
                }
            }
        }.toList()

        val rounds = events.filterIsInstance<AgentEvent.RoundStarted>()
        assertEquals(2, rounds.size)
        assertTrue(rounds[0].roundId != rounds[1].roundId)
        assertEquals(AgentEvent.Text("我来查一下。"), events[1])
        assertTrue(events[2] is AgentEvent.RoundCommitted)
        assertTrue(events[3] is AgentEvent.ToolRun)
        assertTrue(events[4] is AgentEvent.ToolFinished)
        assertEquals(AgentEvent.Text("今天的新闻如下。"), events[6])
        assertEquals(rounds.map { it.roundId },
            dao.messages.filter { it.role == "assistant" }.map { it.clientRoundId })
        assertEquals(
            listOf("我来查一下。", "今天的新闻如下。"),
            dao.messages.filter { it.role == "assistant" }.map { it.content }
        )
    }

    @Test
    fun `unknown tool returns an error result instead of crashing`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "hi"))
        var round = 0
        loop(dao).runWith(1, emptyList()) {
            AgentLoop.Streamer { _, _ ->
                round++
                if (round == 1) {
                    flowOf(ChatDelta.ToolCalls(listOf(ToolCall("c", "missing_tool", "{}"))))
                } else {
                    flowOf(ChatDelta.Text("好的"))
                }
            }
        }.toList()
        val toolRow = dao.messages.first { it.role == ChatRole.TOOL.wire }
        assertTrue(toolRow.content.contains("未知工具"))
    }

    @Test
    fun `empty first round throws Empty`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "hi"))
        val result = runCatching {
            loop(dao).runWith(1, emptyList()) {
                AgentLoop.Streamer { _, _ -> flowOf() }
            }.toList()
        }
        assertTrue(result.exceptionOrNull() is AiClientException.Empty)
    }

    @Test
    fun `system override replaces persisted system message for the run only`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.SYSTEM to "旧提示词", ChatRole.USER to "你好"))
        var seen: List<ChatMessage> = emptyList()
        loop(dao).runWith(1, emptyList(), systemPrompt = "新提示词") {
            AgentLoop.Streamer { messages, _ ->
                seen = messages
                flowOf(ChatDelta.Text("好"))
            }
        }.toList()

        assertEquals(ChatRole.SYSTEM, seen.first().role)
        assertEquals("新提示词", seen.first().content)
        assertEquals(1, seen.count { it.role == ChatRole.SYSTEM })
        // 落库的系统消息保持原快照。
        assertEquals("旧提示词", dao.messages.first { it.role == ChatRole.SYSTEM.wire }.content)
    }

    @Test
    fun `long history is windowed starting at a user message`() = runTest {
        // system + 30 条 user/assistant 交替（user 在偶数位）。
        val turns = buildList {
            add(ChatRole.SYSTEM to "s")
            repeat(15) { i ->
                add(ChatRole.USER to "问${i}")
                add(ChatRole.ASSISTANT to "答${i}")
            }
        }
        val dao = FakeChatDao(seed(*turns.toTypedArray()))
        var seen: List<ChatMessage> = emptyList()
        loop(dao).runWith(1, emptyList()) {
            AgentLoop.Streamer { messages, _ ->
                seen = messages
                flowOf(ChatDelta.Text("ok"))
            }
        }.toList()

        // 30 条对话取尾窗 20 条，起点恰好是 user，system 恒在。
        assertEquals(ChatRole.SYSTEM, seen.first().role)
        assertEquals(21, seen.size)
        assertEquals(ChatRole.USER, seen[1].role)
        assertEquals("问5", seen[1].content)
        assertEquals("答14", seen.last().content)
    }

    @Test
    fun `window never strands tool results from their call`() = runTest {
        // 构造 user 之后跟一长串 assistant(toolCalls)+tool 的历史，窗口起点若切进中段必然产生孤儿 tool。
        val entities = buildList {
            add(MessageEntity(id = 1, conversationId = 1, role = ChatRole.SYSTEM.wire, content = "s", createdAt = 0))
            add(MessageEntity(id = 2, conversationId = 1, role = ChatRole.USER.wire, content = "开始", createdAt = 1))
            var id = 3L
            repeat(12) { i ->
                add(
                    MessageEntity(
                        id = id++, conversationId = 1, role = ChatRole.ASSISTANT.wire, content = "",
                        toolCallsJson = """[{"id":"c$i","name":"echo_tool","arguments":"{}"}]""",
                        createdAt = 2L + i * 2
                    )
                )
                add(
                    MessageEntity(
                        id = id++, conversationId = 1, role = ChatRole.TOOL.wire, content = "r$i",
                        toolCallId = "c$i", createdAt = 3L + i * 2
                    )
                )
            }
        }
        val dao = FakeChatDao(entities)
        var seen: List<ChatMessage> = emptyList()
        loop(dao).runWith(1, emptyList()) {
            AgentLoop.Streamer { messages, _ ->
                seen = messages
                flowOf(ChatDelta.Text("ok"))
            }
        }.toList()

        // 尾部 20 条内没有 user，向前扩到唯一的 user，全量 24 条都带上。
        assertEquals(ChatRole.USER, seen[1].role)
        val toolIds = seen.filter { it.role == ChatRole.TOOL }.map { it.toolCallId }
        val callIds = seen.filter { it.role == ChatRole.ASSISTANT }
            .flatMap { it.toolCalls }
            .map { it.id }
        assertEquals(toolIds.toSet(), callIds.toSet())
    }

    // ---- runDetached：段评讨论串等轻量场景的不落库循环 ----

    @Test
    fun `detached run streams text and writes nothing to the dao`() = runTest {
        val dao = FakeChatDao(emptyList())
        val history = listOf(
            ChatMessage(ChatRole.SYSTEM, "讨论区规则"),
            ChatMessage(ChatRole.USER, "你怎么看这段")
        )
        val events = loop(dao).runDetachedWith(history, emptyList(), maxRounds = 3) {
            AgentLoop.Streamer { _, _ -> flowOf(ChatDelta.Text("我认"), ChatDelta.Text("为很妙")) }
        }.toList()

        assertEquals(listOf<AgentEvent>(AgentEvent.Text("我认"), AgentEvent.Text("为很妙")), events)
        assertTrue("讨论内容绝不落聊天消息表", dao.messages.isEmpty())
    }

    @Test
    fun `detached run executes tools and feeds results to the next round`() = runTest {
        val dao = FakeChatDao(emptyList())
        val tool = EchoTool("第 2 章的雪是白色的")
        val signedCall = ToolCall("call_1", "echo_tool", "{}", thoughtSignature = "native-signature")
        var round = 0
        val events = loop(dao).runDetachedWith(
            listOf(ChatMessage(ChatRole.USER, "前文的雪什么颜色")),
            listOf(tool),
            maxRounds = 3
        ) {
            AgentLoop.Streamer { messages, _ ->
                round++
                if (round == 1) {
                    flowOf(ChatDelta.ToolCalls(listOf(signedCall)))
                } else {
                    assertEquals(ChatRole.TOOL, messages.last().role)
                    assertEquals(signedCall, messages.flatMap { it.toolCalls }.single())
                    flowOf(ChatDelta.Text("是白色的"))
                }
            }
        }.toList()

        assertEquals(1, tool.invocations)
        assertTrue(events.any { it is AgentEvent.ToolRun })
        assertTrue(events.any { it is AgentEvent.ToolFinished && it.succeeded })
        assertEquals("是白色的", events.filterIsInstance<AgentEvent.Text>().joinToString("") { it.text })
        assertTrue(dao.messages.isEmpty())
    }

    @Test
    fun `detached run requires a user message`() = runTest {
        val dao = FakeChatDao(emptyList())
        val result = runCatching {
            loop(dao).runDetachedWith(
                listOf(ChatMessage(ChatRole.SYSTEM, "只有系统")),
                emptyList(),
                maxRounds = 3
            ) {
                AgentLoop.Streamer { _, _ -> flowOf(ChatDelta.Text("不该到这")) }
            }.toList()
        }
        assertTrue(result.exceptionOrNull() is AiClientException.Empty)
    }

    private class NamedTool(name: String, private val onRun: suspend () -> String) : AgentTool {
        override val displayName: String = name
        override val spec: ToolSpec = ToolSpec(name = name, description = "test", parameters = buildJsonObject { put("type", "object") })
        override suspend fun execute(arguments: JsonObject): ToolResult = ToolResult.Success(onRun())
    }

    @Test
    fun `read-only calls of one round run concurrently and persist in call order`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "比较两个人物"))
        var running = 0
        var maxRunning = 0
        suspend fun work(value: String): String {
            running++
            maxRunning = maxOf(maxRunning, running)
            kotlinx.coroutines.yield()
            running--
            return value
        }
        val tools = listOf(
            NamedTool("search_book") { work("甲") },
            NamedTool("grep_book") { work("乙") },
            NamedTool("list_chapters") { work("丙") }
        )
        var round = 0
        loop(dao).runWith(1, tools) {
            AgentLoop.Streamer { _, _ ->
                if (round++ == 0) flowOf(ChatDelta.ToolCalls(listOf(
                    ToolCall("c1", "search_book", "{}"), ToolCall("c2", "grep_book", "{}"), ToolCall("c3", "list_chapters", "{}")
                ))) else flowOf(ChatDelta.Text("好"))
            }
        }.toList()
        assertEquals(3, maxRunning)
        val toolRows = dao.messages.filter { it.role == ChatRole.TOOL.wire }
        assertEquals(listOf("c1", "c2", "c3"), toolRows.map { it.toolCallId })
        assertEquals(listOf("甲", "乙", "丙"), toolRows.map { it.content })
    }

    @Test
    fun `write calls are not run alongside other calls`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "记下来"))
        var running = 0
        var overlap = false
        suspend fun work(): String {
            running++
            if (running > 1) overlap = true
            kotlinx.coroutines.yield()
            running--
            return "ok"
        }
        val tools = listOf(NamedTool("write_note") { work() }, NamedTool("add_annotation") { work() })
        var round = 0
        loop(dao).runWith(1, tools) {
            AgentLoop.Streamer { _, _ ->
                if (round++ == 0) flowOf(ChatDelta.ToolCalls(listOf(
                    ToolCall("w1", "write_note", "{}"), ToolCall("w2", "add_annotation", "{}")
                ))) else flowOf(ChatDelta.Text("好"))
            }
        }.toList()
        assertTrue(!overlap)
    }

    @Test
    fun `interrupted tool calls are paired before the next request`() {
        val history = listOf(
            ChatMessage(ChatRole.USER, "问"),
            ChatMessage(ChatRole.ASSISTANT, "", toolCalls = listOf(ToolCall("a", "search_book", "{}"), ToolCall("b", "grep_book", "{}"))),
            ChatMessage(ChatRole.TOOL, "结果a", toolCallId = "a"),
            ChatMessage(ChatRole.TOOL, "孤立", toolCallId = "zzz"),
            ChatMessage(ChatRole.USER, "继续")
        )
        val repaired = loop(FakeChatDao(emptyList())).pairToolResults(history)
        assertEquals(listOf(ChatRole.USER, ChatRole.ASSISTANT, ChatRole.TOOL, ChatRole.TOOL, ChatRole.USER), repaired.map { it.role })
        assertEquals(listOf("a", "b"), repaired.filter { it.role == ChatRole.TOOL }.map { it.toolCallId })
        assertEquals("结果a", repaired[2].content)
    }

    @Test
    fun `transient tool failure is retried locally without an extra model round`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "查一下"))
        var invocations = 0
        val tool = object : AgentTool {
            override val displayName = "会临时失败的查询"
            override val spec = ToolSpec(
                name = "flaky_tool",
                description = "test",
                parameters = buildJsonObject { put("type", "object") }
            )

            override suspend fun execute(arguments: JsonObject): ToolResult {
                invocations++
                return if (invocations == 1) ToolResult.Failure("READ_FAILED", "首次读取失败")
                else ToolResult.Success("第二次成功")
            }
        }
        var modelRounds = 0
        val toolResultsSeenByModel = ArrayList<String>()
        val events = loop(dao).runWith(1, listOf(tool)) {
            AgentLoop.Streamer { messages, _ ->
                modelRounds++
                if (modelRounds == 1) {
                    flowOf(ChatDelta.ToolCalls(listOf(ToolCall("c1", "flaky_tool", "{}"))))
                } else {
                    toolResultsSeenByModel += messages.last().content
                    flowOf(ChatDelta.Text("完成"))
                }
            }
        }.toList()

        assertEquals(2, invocations)
        assertEquals(2, modelRounds)
        assertEquals(listOf("第二次成功"), toolResultsSeenByModel)
        assertTrue(events.any { it is AgentEvent.ToolFinished && it.succeeded && it.resultPreview == "第二次成功" })
    }

    @Test
    fun `exhausted local retry tells the model not to repeat the same call`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "查一下"))
        val tool = EchoTool(ToolResult.Failure("READ_FAILED", "读取失败"))
        var modelRounds = 0
        var toolResultSeenByModel = ""
        loop(dao).runWith(1, listOf(tool)) {
            AgentLoop.Streamer { messages, _ ->
                modelRounds++
                if (modelRounds == 1) {
                    flowOf(ChatDelta.ToolCalls(listOf(ToolCall("c1", "echo_tool", "{}"))))
                } else {
                    toolResultSeenByModel = messages.last().content
                    flowOf(ChatDelta.Text("算了"))
                }
            }
        }.toList()

        assertEquals(2, tool.invocations)
        assertTrue(toolResultSeenByModel.contains("本地重试 1 次仍失败"))
        assertTrue(toolResultSeenByModel.contains("不要原样重试"))
    }

    @Test
    fun `identical failed call is not executed twice in one turn`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "查一下"))
        val tool = EchoTool(ToolResult.Failure("INVALID_ARGUMENT", "参数错误"))
        var modelRounds = 0
        loop(dao).runWith(1, listOf(tool)) {
            AgentLoop.Streamer { _, _ ->
                modelRounds++
                when (modelRounds) {
                    1 -> flowOf(ChatDelta.ToolCalls(listOf(ToolCall("c1", "echo_tool", "{\"x\":1}"))))
                    2 -> flowOf(ChatDelta.ToolCalls(listOf(ToolCall("c2", "echo_tool", "{\"x\":1}"))))
                    else -> flowOf(ChatDelta.Text("换一种问法"))
                }
            }
        }.toList()

        assertEquals(1, tool.invocations)
        val toolRows = dao.messages.filter { it.role == ChatRole.TOOL.wire }
        assertEquals(2, toolRows.size)
        assertTrue(toolRows.last().content.contains("相同调用本轮已失败"))
    }

    @Test
    fun `older tool results are folded while current and previous questions stay intact`() = runTest {
        fun row(
            id: Long,
            role: ChatRole,
            content: String,
            toolCallId: String? = null,
            calls: List<ToolCall> = emptyList()
        ) = MessageEntity(
            id = id, conversationId = 1, role = role.wire, content = content,
            toolCallsJson = calls.takeIf { it.isNotEmpty() }
                ?.let { AiJson.encodeToString(ListSerializer(ToolCall.serializer()), it) },
            toolCallId = toolCallId, createdAt = id
        )
        val firstResult = """{"status":"complete","scope":{"from_chapter":1,"to_chapter":120},"count":{"value":37,"relation":"exact"},"samples":[{"matched_text":"猫","context_text":"${"长上下文".repeat(40)}","source_ref":"s1.x"}],"next_cursor":null}"""
        val secondResult = """{"status":"complete","scope":{"from_chapter":1,"to_chapter":120},"count":{"value":12,"relation":"exact"},"samples":[{"matched_text":"狗","context_text":"${"上下文".repeat(40)}"}],"next_cursor":null}"""
        val seeded = listOf(
            row(1, ChatRole.USER, "第一问"),
            row(2, ChatRole.ASSISTANT, "", calls = listOf(ToolCall("c1", "grep_book", "{\"pattern\":\"A\"}"))),
            row(3, ChatRole.TOOL, firstResult, toolCallId = "c1"),
            row(4, ChatRole.ASSISTANT, "第一问的回答"),
            row(5, ChatRole.USER, "第二问"),
            row(6, ChatRole.ASSISTANT, "", calls = listOf(ToolCall("c2", "grep_book", "{\"pattern\":\"B\"}"))),
            row(7, ChatRole.TOOL, secondResult, toolCallId = "c2"),
            row(8, ChatRole.ASSISTANT, "第二问的回答"),
            row(9, ChatRole.USER, "第三问")
        )
        val dao = FakeChatDao(seeded)
        var seen: List<ChatMessage> = emptyList()
        loop(dao).runWith(1, emptyList()) {
            AgentLoop.Streamer { messages, _ ->
                seen = messages
                flowOf(ChatDelta.Text("第三问的回答"))
            }
        }.toList()

        val firstFolded = seen.first { it.role == ChatRole.TOOL && it.toolCallId == "c1" }
        assertTrue(firstFolded.content.startsWith("[历史工具结果已折叠]"))
        assertTrue(firstFolded.content.contains("grep_book"))
        assertTrue(firstFolded.content.contains("命中 37 次"))
        val secondKept = seen.first { it.role == ChatRole.TOOL && it.toolCallId == "c2" }
        assertEquals(secondResult, secondKept.content)
        assertEquals(listOf("c1", "c2"), seen.flatMap { it.toolCalls }.map { it.id })
        assertEquals(
            listOf("{\"pattern\":\"A\"}", "{\"pattern\":\"B\"}"),
            seen.flatMap { it.toolCalls }.map { it.arguments }
        )
        assertEquals(firstResult, dao.messages.first { it.toolCallId == "c1" }.content)

        val daoUnfolded = FakeChatDao(seeded)
        var seenUnfolded: List<ChatMessage> = emptyList()
        loop(daoUnfolded).runWith(1, emptyList(), foldOldToolResults = false) {
            AgentLoop.Streamer { messages, _ ->
                seenUnfolded = messages
                flowOf(ChatDelta.Text("第三问的回答"))
            }
        }.toList()
        assertEquals(firstResult, seenUnfolded.first { it.toolCallId == "c1" }.content)
    }

    @Test
    fun `current turn tool results all stay full through the final answer`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "问"))
        val tool = EchoTool("工具结果")
        var round = 0
        var finalHistory: List<ChatMessage> = emptyList()
        loop(dao).runWith(1, listOf(tool)) {
            AgentLoop.Streamer { messages, _ ->
                round++
                if (round <= 3) {
                    flowOf(ChatDelta.ToolCalls(listOf(ToolCall("c$round", "echo_tool", "{\"q\":\"$round\"}"))))
                } else {
                    finalHistory = messages
                    flowOf(ChatDelta.Text("最终回答"))
                }
            }
        }.toList()

        val toolResults = finalHistory.filter { it.role == ChatRole.TOOL }
        assertEquals(listOf("c1", "c2", "c3"), toolResults.map { it.toolCallId })
        assertEquals(listOf("工具结果", "工具结果", "工具结果"), toolResults.map { it.content })
    }

    @Test
    fun `token budget forces a tool-less final answer`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "问"))
        val tool = EchoTool("工具结果")
        val toolLists = ArrayList<List<String>>()
        var round = 0
        loop(dao).runWith(1, listOf(tool), tokenBudget = 100) {
            AgentLoop.Streamer { _, tools ->
                toolLists += tools.map { it.name }
                round++
                if (round == 1) {
                    flowOf(
                        ChatDelta.ToolCalls(listOf(ToolCall("c1", "echo_tool", "{}"))),
                        ChatDelta.Usage(80, 20, 100)
                    )
                } else {
                    flowOf(ChatDelta.Text("基于现有资料的最终回答"))
                }
            }
        }.toList()

        assertEquals(listOf(listOf("echo_tool"), emptyList()), toolLists)
        assertEquals(1, tool.invocations)
        assertEquals("基于现有资料的最终回答", dao.messages.last().content)
    }

    @Test
    fun `last allowed round answers without tools`() = runTest {
        val dao = FakeChatDao(seed(ChatRole.USER to "问"))
        val tool = EchoTool("工具结果")
        val toolLists = ArrayList<List<String>>()
        var round = 0
        loop(dao).runWith(1, listOf(tool), maxRounds = 2) {
            AgentLoop.Streamer { _, tools ->
                toolLists += tools.map { it.name }
                round++
                if (round == 1) {
                    flowOf(ChatDelta.ToolCalls(listOf(ToolCall("c1", "echo_tool", "{}"))))
                } else {
                    flowOf(ChatDelta.Text("最终回答"))
                }
            }
        }.toList()

        assertEquals(listOf(listOf("echo_tool"), emptyList()), toolLists)
        assertEquals("最终回答", dao.messages.last().content)
    }
}
