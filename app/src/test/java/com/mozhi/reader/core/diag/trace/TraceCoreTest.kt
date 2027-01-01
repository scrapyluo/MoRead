package com.mozhi.reader.core.diag.trace

import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.Json
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class TraceCoreTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `sanitizer removes sensitive json fields and token patterns without touching max_tokens`() {
        val input = """{"model":"x","max_tokens":2048,"api_key":"abc123","nested":{"authorization":"Bearer abc"}}""" +
            " text sk-ant-abcdefghijklmnopqrstuvwxyz123456 and ghp_abcdefghijklmnopqrstuvwxyz123456"
        val sanitized = TraceSanitizer.sanitize(input)
        assertFalse(sanitized.text.contains("abc123"))
        assertFalse(sanitized.text.contains("abcdefghijklmnopqrstuvwxyz123456"))
        assertTrue(sanitized.text.contains("max_tokens\":2048"))
        assertTrue(sanitized.text.contains("[REDACTED]"))
        assertTrue(sanitized.redactions >= 4)
        assertFalse(TraceSanitizer.hasHighConfidenceSecret(sanitized.text))
    }

    @Test
    fun `openai sse preserves cached and reasoning usage`() {
        val raw = """
            data: {"id":"chatcmpl-1","choices":[{"delta":{"content":"hi"},"finish_reason":null}]}

            data: {"id":"chatcmpl-1","choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":100,"completion_tokens":20,"total_tokens":120,"prompt_tokens_details":{"cached_tokens":80},"completion_tokens_details":{"reasoning_tokens":5}}}

            data: [DONE]
        """.trimIndent()
        val parsed = TraceUsageParser.parse(raw, streaming = true)
        assertEquals("stop", parsed.finishReason)
        assertEquals("chatcmpl-1", parsed.responseId)
        assertNotNull(parsed.usage)
        val summary = TraceUsageParser.summarize(parsed.usage)
        assertEquals(100L, summary.inputTokens)
        assertEquals(20L, summary.outputTokens)
        assertEquals(80L, summary.cachedTokens)
        assertEquals(5L, summary.reasoningTokens)
    }

    @Test
    fun `claude split usage events are merged`() {
        val raw = """
            event: message_start
            data: {"type":"message_start","message":{"id":"msg_1","usage":{"input_tokens":10,"cache_read_input_tokens":90,"cache_creation_input_tokens":5}}}

            event: message_delta
            data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":7}}
        """.trimIndent()
        val parsed = TraceUsageParser.parse(raw, streaming = true)
        assertEquals("end_turn", parsed.finishReason)
        val summary = TraceUsageParser.summarize(parsed.usage)
        assertEquals(10L, summary.inputTokens)
        assertEquals(7L, summary.outputTokens)
        assertEquals(90L, summary.cachedTokens)
        assertEquals(5L, summary.cacheCreationTokens)
    }

    @Test
    fun `gemini usage metadata is parsed`() {
        val raw = """{"candidates":[{"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":12,"candidatesTokenCount":3,"thoughtsTokenCount":4,"cachedContentTokenCount":8}}"""
        val parsed = TraceUsageParser.parse(raw, streaming = false)
        assertEquals("STOP", parsed.finishReason)
        val summary = TraceUsageParser.summarize(parsed.usage)
        assertEquals(12L, summary.inputTokens)
        assertEquals(3L, summary.outputTokens)
        assertEquals(4L, summary.reasoningTokens)
        assertEquals(8L, summary.cachedTokens)
    }

    @Test
    fun `response tee preserves bytes and records usage while sanitizing response`() {
        val dir = Files.createTempDirectory("trace-tee").toFile()
        try {
            val meta = TraceCallMeta(
                traceId = "tr_test",
                conversationId = 1,
                startedAt = System.currentTimeMillis(),
                purpose = TracePurpose.MAIN_ANSWER,
                method = "POST",
                url = "https://example.test/v1/chat/completions"
            )
            val writer = TraceCallWriter(dir, meta, System.nanoTime(), streaming = true) {}
            writer.setStreaming(true)
            writer.setStatus(200)
            val body = "data: {\"id\":\"r1\",\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2}}\n\n" +
                "data: {\"api_key\":\"sk-abcdefghijklmnopqrstuvwxyz123456\"}\n\ndata: [DONE]\n"
            val response = Response.Builder()
                .request(Request.Builder().url("https://example.test/v1/chat/completions").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("text/event-stream".toMediaType()))
                .build()
            val wrapped = TraceResponseTee.wrap(response, writer)
            assertEquals(body, wrapped.body!!.source().readUtf8())
            val saved = json.decodeFromString(TraceCallMeta.serializer(), File(dir, "meta.json").readText())
            assertFalse(saved.responseIncomplete)
            assertEquals(10L, TraceUsageParser.summarize(saved.usage).inputTokens)
            assertEquals(2L, TraceUsageParser.summarize(saved.usage).outputTokens)
            val responseText = File(dir, "response.sse").readText()
            assertFalse(responseText.contains("sk-abcdefghijklmnopqrstuvwxyz123456"))
            assertTrue(responseText.contains("[REDACTED]"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `embedding response vectors are replaced with a size placeholder`() {
        val dir = Files.createTempDirectory("trace-embedding").toFile()
        try {
            val meta = TraceCallMeta(
                traceId = "tr_embed",
                conversationId = 2,
                startedAt = System.currentTimeMillis(),
                purpose = TracePurpose.EMBEDDING,
                method = "POST",
                url = "https://relay.example/v1/embeddings"
            )
            val writer = TraceCallWriter(dir, meta, System.nanoTime(), streaming = false) {}
            writer.setStatus(200)
            writer.append("""{"data":[{"embedding":[0.1,0.2,0.3],"index":0}],"usage":{"prompt_tokens":5}}""".toByteArray())
            writer.markEof()
            val text = File(dir, "response.json").readText()
            assertTrue(text.contains("[omitted 3 floats]"))
            assertFalse(text.contains("0.1,0.2"))
            val saved = json.decodeFromString(TraceCallMeta.serializer(), File(dir, "meta.json").readText())
            assertEquals(5L, TraceUsageParser.summarize(saved.usage).inputTokens)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `aes gcm round trip and wrong passphrase leaves no output file`() {
        val dir = Files.createTempDirectory("trace-crypto").toFile()
        try {
            val plain = File(dir, "plain.zip").apply { writeBytes(ByteArray(64 * 1024) { (it * 31).toByte() }) }
            val enc = File(dir, "plain.enc")
            val dec = File(dir, "plain.out")
            val pass = "correct horse battery staple".toCharArray()
            TraceCrypto.encryptFile(plain, enc, pass)
            assertTrue(enc.length() > plain.length())
            TraceCrypto.decryptFile(enc, dec, pass)
            assertTrue(plain.readBytes().contentEquals(dec.readBytes()))

            val wrong = File(dir, "wrong.out")
            runCatching { TraceCrypto.decryptFile(enc, wrong, "wrong passphrase".toCharArray()) }
                .onSuccess { throw AssertionError("wrong passphrase should fail") }
            assertFalse(wrong.exists())
            assertFalse(File(dir, "wrong.out.part").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `node decrypt script reads android encrypted file`() {
        val script = findDecryptScript()
        assumeTrue("node decrypt script not found", script != null)
        assumeTrue("node not available", runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val dir = Files.createTempDirectory("trace-node").toFile()
        try {
            val plain = File(dir, "plain.bin").apply { writeBytes("hello trace 墨知".toByteArray()) }
            val enc = File(dir, "plain.enc")
            val out = File(dir, "plain.zip")
            TraceCrypto.encryptFile(plain, enc, "node-passphrase-123".toCharArray())
            val process = ProcessBuilder("node", script!!.absolutePath, enc.absolutePath, out.absolutePath)
                .apply { environment()["TRACE_PASSPHRASE"] = "node-passphrase-123" }
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output, 0, process.waitFor())
            assertTrue(plain.readBytes().contentEquals(out.readBytes()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `tool calls are detected across wire dialects`() {
        val openAi = TraceUsageParser.parse(
            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"name\":\"grep_book\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n",
            streaming = true
        )
        assertTrue(openAi.hasToolCalls)
        val openAiStop = TraceUsageParser.parse(
            "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n",
            streaming = true
        )
        assertFalse(openAiStop.hasToolCalls)
        val claude = TraceUsageParser.parse(
            "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"tool_use\",\"id\":\"t1\",\"name\":\"search_book\"}}\n",
            streaming = true
        )
        assertTrue(claude.hasToolCalls)
        val gemini = TraceUsageParser.parse(
            """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"search_book","args":{}}}]},"finishReason":"STOP"}]}""",
            streaming = false
        )
        assertTrue(gemini.hasToolCalls)
        val responses = TraceUsageParser.parse(
            "data: {\"type\":\"response.output_item.added\",\"item\":{\"type\":\"function_call\",\"name\":\"search_book\"}}\n",
            streaming = true
        )
        assertTrue(responses.hasToolCalls)
    }

    @Test
    fun `main answer with tool calls is finalized as main tool round`() {
        val dir = Files.createTempDirectory("trace-tool-round").toFile()
        try {
            val meta = TraceCallMeta(
                traceId = "tr_tool_round",
                conversationId = 3,
                startedAt = System.currentTimeMillis(),
                purpose = TracePurpose.MAIN_ANSWER,
                method = "POST",
                url = "https://relay.example/v1/chat/completions"
            )
            val writer = TraceCallWriter(dir, meta, System.nanoTime(), streaming = true) {}
            writer.setStatus(200)
            writer.append(
                ("data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"name\":\"grep_book\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n" +
                    "data: [DONE]\n").toByteArray()
            )
            writer.markEof()
            val saved = json.decodeFromString(TraceCallMeta.serializer(), File(dir, "meta.json").readText())
            assertEquals(TracePurpose.MAIN_TOOL_ROUND, saved.purpose)
            assertEquals("tool_calls", saved.finishReason)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `legacy trace purposes are refined for display`() {
        fun meta(
            purpose: TracePurpose = TracePurpose.MAIN_ANSWER,
            finish: String? = null,
            url: String = "https://relay.example/v1/chat/completions"
        ) = TraceCallMeta(
            traceId = "t",
            conversationId = 1,
            startedAt = 1,
            purpose = purpose,
            method = "POST",
            url = url,
            finishReason = finish
        )
        assertEquals(TracePurpose.MAIN_TOOL_ROUND, meta(finish = "tool_calls").displayPurpose())
        assertEquals(TracePurpose.MAIN_TOOL_ROUND, meta(finish = "tool_use").displayPurpose())
        assertEquals(TracePurpose.RERANK, meta(url = "https://open.cherryin.net/v1/rerank").displayPurpose())
        assertEquals(TracePurpose.EMBEDDING, meta(url = "https://relay.example/v1/embeddings").displayPurpose())
        assertEquals(TracePurpose.MAIN_ANSWER, meta(finish = "stop").displayPurpose())
        assertEquals(TracePurpose.TOOL_PLANNER, meta(purpose = TracePurpose.TOOL_PLANNER, finish = "tool_use").displayPurpose())
        assertEquals(TracePurpose.MAIN_TOOL_ROUND, meta(purpose = TracePurpose.MAIN_TOOL_ROUND, finish = "tool_calls").displayPurpose())
        // Old rerank/embedding calls inside a planner tool round inherited tool_planner.
        assertEquals(
            TracePurpose.RERANK,
            meta(purpose = TracePurpose.TOOL_PLANNER, url = "https://open.cherryin.net/v1/rerank").displayPurpose()
        )
        assertEquals(
            TracePurpose.EMBEDDING,
            meta(purpose = TracePurpose.TOOL_PLANNER, url = "https://relay.example/v1/embeddings").displayPurpose()
        )
        // Non-chat purposes keep their own label even when their request uses an embedding endpoint.
        assertEquals(
            TracePurpose.MEMORY_CONSOLIDATION,
            meta(purpose = TracePurpose.MEMORY_CONSOLIDATION, url = "https://relay.example/v1/embeddings").displayPurpose()
        )
    }

    @Test
    fun `sub call trace keeps parent attribution with own purpose and call site`() {
        val parent = ApiTraceContext(
            conversationId = 9L,
            purpose = TracePurpose.MAIN_ANSWER,
            turnId = "turn-1",
            roundId = "round-1",
            modelRole = "main"
        )
        val sub = parent.forSubCall(TracePurpose.RERANK, "ConfiguredChunkReranker")
        assertEquals(TracePurpose.RERANK, sub.purpose)
        assertEquals("ConfiguredChunkReranker", sub.callSite)
        assertEquals(9L, sub.conversationId)
        assertEquals("turn-1", sub.turnId)
        assertEquals("round-1", sub.roundId)
        assertEquals("main", sub.modelRole)
    }

    private fun findDecryptScript(): File? {
        var current: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(6) {
            val candidate = File(current, "tools/trace/decrypt-trace.mjs")
            if (candidate.isFile) return candidate
            current = current?.parentFile
        }
        return null
    }
}
