package com.mozhi.reader.core.diag.trace

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.mozhi.reader.core.database.dao.ChatDao
import com.mozhi.reader.core.database.entity.ConversationEntity
import com.mozhi.reader.core.database.entity.MessageEntity
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceStoreBundleTest {
    @Test
    fun `store writes complete trace and bundle contains sanitized request response and usage`() = runBlocking {
        val root = Files.createTempDirectory("trace-store").toFile()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val context = mockk<Context>()
            every { context.filesDir } returns root
            every { context.cacheDir } returns File(root, "cache").apply { mkdirs() }
            val prefs = PreferenceDataStoreFactory.create(scope = scope) {
                File(root, "trace-test.preferences_pb")
            }
            val store = SessionTraceStore(context, prefs)
            store.setEnabled(true)

            val dao = mockk<ChatDao>()
            coEvery { dao.getConversation(7L) } returns ConversationEntity(
                id = 7L,
                bookId = null,
                title = "测试会话",
                type = "LIBRARY_COMPANION",
                createdAt = 1000,
                updatedAt = 1000
            )
            coEvery { dao.getMessages(7L) } returns listOf(
                MessageEntity(
                    id = 1L,
                    conversationId = 7L,
                    role = "user",
                    content = "问题",
                    createdAt = 1001,
                    clientRoundId = "round-1"
                )
            )
            val builder = TraceBundleBuilder(context, dao, store)

            val writer = store.startCall(
                context = ApiTraceContext(7L, TracePurpose.MAIN_ANSWER, roundId = "round-1"),
                method = "POST",
                url = "https://relay.example/v1/chat/completions",
                streaming = true,
                requestBody = """{"model":"gpt-test","stream":true,"messages":[{"role":"user","content":"hi"}],"max_tokens":1024}""",
                requestBytes = 96,
                requestTruncated = false,
                redactions = 0,
                startedAtNanos = System.nanoTime()
            )
            assertNotNull(writer)
            writer!!.setStreaming(true)
            writer.setStatus(200)
            writer.append(
                ("data: {\"id\":\"r1\",\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]," +
                    "\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20,\"prompt_tokens_details\":{\"cached_tokens\":70}}}\n\n" +
                    "data: [DONE]\n").toByteArray()
            )
            writer.markEof()

            val summaries = store.listSummaries()
            assertEquals(1, summaries.size)
            val summary = summaries.single()
            assertEquals(7L, summary.conversationId)
            assertEquals(1, summary.callCount)
            assertEquals(100L, summary.usage.inputTokens)
            assertEquals(70L, summary.usage.cachedTokens)
            assertEquals(0, summary.usageMissingCalls)

            val callEntries = store.listCalls(7L, summary.traceId)
            assertEquals(1, callEntries.size)
            assertEquals("gpt-test", callEntries.single().meta.model)
            val callBody = store.loadCallBody(7L, summary.traceId, callEntries.single().dirName)
            assertTrue(callBody.requestText!!.contains("gpt-test"))
            assertTrue(callBody.responseText!!.contains("[DONE]"))
            assertEquals("response.sse", callBody.responseFileName)

            val zip = builder.build(summary, generatedAt = 1234)
            assertTrue(zip.isFile)
            val entries = mutableMapOf<String, String>()
            ZipInputStream(zip.inputStream()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    entries[entry.name] = input.readBytes().toString(Charsets.UTF_8)
                }
            }
            assertTrue(entries.containsKey("manifest.json"))
            assertTrue(entries.containsKey("calls/1/request.json"))
            assertTrue(entries.containsKey("calls/1/response.sse"))
            val manifest = Json { ignoreUnknownKeys = true }
                .decodeFromString(TraceManifest.serializer(), entries.getValue("manifest.json"))
            assertEquals(1, manifest.callCount)
            assertEquals("gpt-test", manifest.calls.single().model)
            assertEquals(100L, manifest.usage.inputTokens)
            assertEquals("测试会话", manifest.conversation.title)
            assertEquals(1, manifest.messages.size)
            assertFalse(entries.getValue("calls/1/request.json").contains("sk-"))
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `legacy trace calls are summarized and exported with corrected purposes`() = runBlocking {
        val root = Files.createTempDirectory("trace-legacy").toFile()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val context = mockk<Context>()
            every { context.filesDir } returns root
            every { context.cacheDir } returns File(root, "cache").apply { mkdirs() }
            val prefs = PreferenceDataStoreFactory.create(scope = scope) {
                File(root, "trace-legacy.preferences_pb")
            }
            val store = SessionTraceStore(context, prefs)
            val traceId = "tr_legacy"
            val dir = store.traceDir(7L, traceId)
            File(dir, "calls").mkdirs()
            File(dir, "trace.json").writeText(
                """{"schemaVersion":1,"traceId":"$traceId","conversationId":7,"startedAt":1000,"captureComplete":true}"""
            )
            fun writeCall(name: String, meta: String) {
                File(dir, "calls/$name").mkdirs()
                File(dir, "calls/$name/meta.json").writeText(meta)
            }
            writeCall(
                "1",
                """{"traceId":"$traceId","conversationId":7,"startedAt":1001,"purpose":"main_answer","method":"POST","url":"https://relay.example/v1/chat/completions","model":"deepseek-flash","status":200,"finishReason":"tool_calls","usageMissing":false}"""
            )
            writeCall(
                "2",
                """{"traceId":"$traceId","conversationId":7,"startedAt":1002,"purpose":"main_answer","method":"POST","url":"https://open.cherryin.net/v1/rerank","model":"qwen/qwen3-reranker-8b","status":200,"usageMissing":false}"""
            )
            writeCall(
                "3",
                """{"traceId":"$traceId","conversationId":7,"startedAt":1003,"purpose":"main_answer","method":"POST","url":"https://relay.example/v1/chat/completions","model":"deepseek-flash","status":200,"finishReason":"stop","usageMissing":false}"""
            )
            writeCall(
                "4",
                """{"traceId":"$traceId","conversationId":7,"startedAt":1004,"purpose":"tool_planner","method":"POST","url":"https://open.cherryin.net/v1/rerank","model":"qwen/qwen3-reranker-8b","status":200,"usageMissing":false}"""
            )
            writeCall(
                "5",
                """{"traceId":"$traceId","conversationId":7,"startedAt":1005,"purpose":"tool_planner","method":"POST","url":"https://relay.example/v1/messages","model":"claude-haiku-5-5","status":200,"finishReason":"tool_use","usageMissing":false}"""
            )

            val summary = store.listSummaries().single()
            assertEquals(
                mapOf(
                    TracePurpose.MAIN_TOOL_ROUND to 1,
                    TracePurpose.RERANK to 2,
                    TracePurpose.MAIN_ANSWER to 1,
                    TracePurpose.TOOL_PLANNER to 1
                ),
                summary.purposes
            )
            val expectedPurposes = listOf(
                TracePurpose.MAIN_TOOL_ROUND,
                TracePurpose.RERANK,
                TracePurpose.MAIN_ANSWER,
                TracePurpose.RERANK,
                TracePurpose.TOOL_PLANNER
            )
            assertEquals(
                expectedPurposes,
                store.listCalls(7L, traceId).map { it.meta.displayPurpose() }
            )

            val dao = mockk<ChatDao>()
            coEvery { dao.getConversation(7L) } returns ConversationEntity(
                id = 7L,
                bookId = null,
                title = "旧追踪",
                type = "COMPANION",
                createdAt = 1000,
                updatedAt = 1000
            )
            coEvery { dao.getMessages(7L) } returns emptyList()
            val zip = TraceBundleBuilder(context, dao, store).build(summary, generatedAt = 1234)
            val entries = mutableMapOf<String, String>()
            ZipInputStream(zip.inputStream()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    entries[entry.name] = input.readBytes().toString(Charsets.UTF_8)
                }
            }
            val lenient = Json { ignoreUnknownKeys = true }
            val manifest = lenient.decodeFromString(TraceManifest.serializer(), entries.getValue("manifest.json"))
            assertEquals(
                expectedPurposes,
                manifest.calls.map { it.purpose }
            )
            assertEquals(
                TracePurpose.MAIN_TOOL_ROUND,
                lenient.decodeFromString(TraceCallMeta.serializer(), entries.getValue("calls/1/meta.json")).purpose
            )
            assertEquals(
                TracePurpose.RERANK,
                lenient.decodeFromString(TraceCallMeta.serializer(), entries.getValue("calls/2/meta.json")).purpose
            )
            assertEquals(
                TracePurpose.RERANK,
                lenient.decodeFromString(TraceCallMeta.serializer(), entries.getValue("calls/4/meta.json")).purpose
            )
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }
}
