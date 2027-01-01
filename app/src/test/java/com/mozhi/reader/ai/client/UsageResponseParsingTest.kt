package com.mozhi.reader.ai.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Non-streaming response parsing across dialects, using real relay payload shapes. */
class UsageResponseParsingTest {
    @Test fun openAiCompatResponseUsageAndMeta() {
        val body = """
            {"choices":[{"finish_reason":"stop","message":{"content":"译文"}}],
             "id":"chatcmpl-2acef6d4","model":"deepseek-flash",
             "usage":{"completion_tokens":254,"completion_tokens_details":{"reasoning_tokens":239},
                      "prompt_tokens":82,"prompt_tokens_details":{"cached_tokens":0},"total_tokens":336}}
        """.trimIndent()
        val parsed = parseUsageResponse(body, ApiDialect.OPENAI)
        val usage = parsed.breakdown!!
        assertEquals(82L, usage.inputTokens)
        assertEquals(254L, usage.outputTokens)
        assertEquals(239L, usage.reasoningTokens)
        assertEquals(336L, usage.totalTokens)
        assertEquals("deepseek-flash", parsed.meta.responseModel)
        assertEquals("chatcmpl-2acef6d4", parsed.meta.responseId)
        assertEquals("stop", parsed.meta.finishReason)
    }

    @Test fun responsesResponseUsageIncludesCacheWrite() {
        val body = """
            {"id":"resp_1","model":"gpt-6.3-astra","status":"completed",
             "output":[],
             "usage":{"input_tokens":10465,
                      "input_tokens_details":{"cached_tokens":0,"cache_write_tokens":7797,
                        "cache_write_tokens_details":{"ttl_30m_tokens":7797,"ttl_12h_tokens":0}},
                      "output_tokens":1553,"output_tokens_details":{"reasoning_tokens":32},
                      "total_tokens":12018}}
        """.trimIndent()
        val parsed = parseUsageResponse(body, ApiDialect.OPENAI_RESPONSES)
        val usage = parsed.breakdown!!
        assertEquals(2668L, usage.inputTokens)
        assertEquals(7797L, usage.cacheWriteShortTokens)
        assertEquals(1553L, usage.outputTokens)
        assertEquals(32L, usage.reasoningTokens)
        assertEquals("gpt-6.3-astra", parsed.meta.responseModel)
        assertEquals("resp_1", parsed.meta.responseId)
        assertEquals("completed", parsed.meta.finishReason)
    }

    @Test fun claudeResponseUsageExcludesCacheFromInput() {
        val body = """
            {"id":"msg_1","model":"claude-haiku-5-5","stop_reason":"end_turn",
             "content":[{"type":"text","text":"hi"}],
             "usage":{"input_tokens":2,"cache_creation_input_tokens":5290,"cache_read_input_tokens":0,
                      "cache_creation":{"ephemeral_5m_input_tokens":5290,"ephemeral_1h_input_tokens":0},
                      "output_tokens":702,"output_tokens_details":{"thinking_tokens":409}}}
        """.trimIndent()
        val parsed = parseUsageResponse(body, ApiDialect.CLAUDE)
        val usage = parsed.breakdown!!
        assertEquals(2L, usage.inputTokens)
        assertEquals(5290L, usage.cacheWriteShortTokens)
        assertEquals(702L, usage.outputTokens)
        assertEquals(409L, usage.reasoningTokens)
        assertEquals("claude-haiku-5-5", parsed.meta.responseModel)
        assertEquals("msg_1", parsed.meta.responseId)
        assertEquals("end_turn", parsed.meta.finishReason)
    }

    @Test fun geminiResponseUsageSplitsCachedAndThoughts() {
        val body = """
            {"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"hi"}]}}],
             "usageMetadata":{"promptTokenCount":100,"cachedContentTokenCount":40,
                              "candidatesTokenCount":20,"thoughtsTokenCount":50,"totalTokenCount":170},
             "modelVersion":"gemini-3-pro","responseId":"resp_g"}
        """.trimIndent()
        val parsed = parseUsageResponse(body, ApiDialect.GEMINI)
        val usage = parsed.breakdown!!
        assertEquals(60L, usage.inputTokens)
        assertEquals(40L, usage.cacheReadTokens)
        assertEquals(70L, usage.outputTokens)
        assertEquals(50L, usage.reasoningTokens)
        assertEquals("gemini-3-pro", parsed.meta.responseModel)
        assertEquals("resp_g", parsed.meta.responseId)
        assertEquals("STOP", parsed.meta.finishReason)
    }

    @Test fun embeddingAndRerankResponsesReportInputTokens() {
        val embedding = parseUsageResponse(
            """{"object":"list","data":[{"index":0,"embedding":[0.1]}],"model":"Qwen/Qwen3-Embedding-8B","usage":{"prompt_tokens":31,"completion_tokens":0,"total_tokens":31}}""",
            ApiDialect.OPENAI
        )
        assertEquals(31L, embedding.breakdown!!.inputTokens)
        assertEquals("Qwen/Qwen3-Embedding-8B", embedding.meta.responseModel)

        val rerank = parseUsageResponse(
            """{"results":[{"index":0,"relevance_score":0.9}],"usage":{"prompt_tokens":4998,"completion_tokens":0,"total_tokens":4998,"prompt_tokens_details":{"cached_tokens":0},"claude_cache_creation_5_m_tokens":0,"claude_cache_creation_1_h_tokens":0}}""",
            ApiDialect.OPENAI
        )
        assertEquals(4998L, rerank.breakdown!!.inputTokens)
        assertEquals(0L, rerank.breakdown!!.outputTokens)
        assertNull(rerank.meta.responseModel)
    }

    @Test fun claudeStreamingEventsMergeUsageAndMeta() {
        val start = parseChatUsageEvent(
            """{"type":"message_start","message":{"id":"msg_1","model":"claude-haiku-5-5","usage":{"input_tokens":2,"cache_creation_input_tokens":5290,"cache_read_input_tokens":0,"cache_creation":{"ephemeral_5m_input_tokens":5290,"ephemeral_1h_input_tokens":0},"output_tokens":6}}}""",
            ApiDialect.CLAUDE
        )!!
        val delta = parseChatUsageEvent(
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":702,"output_tokens_details":{"thinking_tokens":409}}}""",
            ApiDialect.CLAUDE
        )!!
        val merged = start.usage!!.breakdown!!.merge(delta.usage!!.breakdown)
        assertEquals(2L, merged.inputTokens)
        assertEquals(702L, merged.outputTokens)
        assertEquals(5290L, merged.cacheWriteShortTokens)
        assertEquals(409L, merged.reasoningTokens)
        assertEquals("msg_1", start.responseId)
        assertEquals("claude-haiku-5-5", start.responseModel)
        assertEquals("tool_use", delta.finishReason)
        assertNotNull(delta.usage)
    }

    @Test fun responsesStreamingCompletedEventCarriesUsageAndMeta() {
        val event = parseChatUsageEvent(
            """{"type":"response.completed","response":{"id":"resp_1","model":"gpt-6.3-astra","status":"completed","usage":{"input_tokens":14403,"input_tokens_details":{"cached_tokens":0,"cache_write_tokens":11735,"cache_write_tokens_details":{"ttl_30m_tokens":11735,"ttl_12h_tokens":0}},"output_tokens":1023,"output_tokens_details":{"reasoning_tokens":0},"total_tokens":15426}}}""",
            ApiDialect.OPENAI_RESPONSES
        )!!
        assertEquals(2668L, event.usage!!.breakdown!!.inputTokens)
        assertEquals(11735L, event.usage!!.breakdown!!.cacheWriteShortTokens)
        assertEquals(1023L, event.usage!!.breakdown!!.outputTokens)
        assertEquals("gpt-6.3-astra", event.responseModel)
        assertEquals("resp_1", event.responseId)
        assertEquals("completed", event.finishReason)
    }
}
