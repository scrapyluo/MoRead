package com.mozhi.reader.core.usage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixtures below are real usage objects captured from packyapi / relay responses. */
class UsageBreakdownTest {
    private fun parse(raw: String, inclusiveInput: Boolean): UsageBreakdown =
        UsageBreakdownParser.parse(Json.parseToJsonElement(raw).jsonObject, inclusiveInput)

    @Test fun claudeFiveMinuteCacheWriteWithThinkingTokens() {
        val b = parse(
            """{"input_tokens":2,"cache_creation_input_tokens":5290,"cache_read_input_tokens":0,"cache_creation":{"ephemeral_5m_input_tokens":5290,"ephemeral_1h_input_tokens":0},"output_tokens":702,"output_tokens_details":{"thinking_tokens":409}}""",
            inclusiveInput = false
        )
        assertEquals(2L, b.inputTokens)
        assertEquals(702L, b.outputTokens)
        assertEquals(0L, b.cacheReadTokens)
        assertEquals(5290L, b.cacheWriteTokens)
        assertEquals(5290L, b.cacheWriteShortTokens)
        assertEquals(0L, b.cacheWriteLongTokens)
        assertEquals(409L, b.reasoningTokens)
        assertNull(b.totalTokens)
        assertTrue(b.hasUsage)
    }

    @Test fun claudeOneHourCacheWrite() {
        val b = parse(
            """{"input_tokens":10463,"cache_creation_input_tokens":5158,"cache_read_input_tokens":0,"cache_creation":{"ephemeral_5m_input_tokens":0,"ephemeral_1h_input_tokens":5158},"output_tokens":192,"output_tokens_details":{"thinking_tokens":0}}""",
            inclusiveInput = false
        )
        assertEquals(10463L, b.inputTokens)
        assertEquals(5158L, b.cacheWriteTokens)
        assertEquals(0L, b.cacheWriteShortTokens)
        assertEquals(5158L, b.cacheWriteLongTokens)
        assertEquals(192L, b.outputTokens)
        assertEquals(0L, b.reasoningTokens)
    }

    @Test fun claudeCacheRead() {
        val b = parse(
            """{"input_tokens":14016,"cache_creation_input_tokens":0,"cache_read_input_tokens":5158,"cache_creation":{"ephemeral_5m_input_tokens":0,"ephemeral_1h_input_tokens":0},"output_tokens":1439,"output_tokens_details":{"thinking_tokens":145}}""",
            inclusiveInput = false
        )
        assertEquals(14016L, b.inputTokens)
        assertEquals(5158L, b.cacheReadTokens)
        assertEquals(0L, b.cacheWriteTokens)
        assertEquals(1439L, b.outputTokens)
        assertEquals(145L, b.reasoningTokens)
    }

    @Test fun responsesInputIncludesCacheWriteTokens() {
        val call5 = parse(
            """{"input_tokens":10465,"input_tokens_details":{"cached_tokens":0,"cache_write_tokens":7797,"cache_write_tokens_details":{"ttl_30m_tokens":7797,"ttl_12h_tokens":0}},"output_tokens":1553,"output_tokens_details":{"reasoning_tokens":32},"total_tokens":12018}""",
            inclusiveInput = true
        )
        assertEquals(2668L, call5.inputTokens)
        assertEquals(1553L, call5.outputTokens)
        assertEquals(0L, call5.cacheReadTokens)
        assertEquals(7797L, call5.cacheWriteTokens)
        assertEquals(7797L, call5.cacheWriteShortTokens)
        assertEquals(0L, call5.cacheWriteLongTokens)
        assertEquals(32L, call5.reasoningTokens)
        assertEquals(12018L, call5.totalTokens)

        val call10 = parse(
            """{"input_tokens":14403,"input_tokens_details":{"cached_tokens":0,"cache_write_tokens":11735,"cache_write_tokens_details":{"ttl_30m_tokens":11735,"ttl_12h_tokens":0}},"output_tokens":1023,"output_tokens_details":{"reasoning_tokens":0},"total_tokens":15426}""",
            inclusiveInput = true
        )
        assertEquals(2668L, call10.inputTokens)
        assertEquals(11735L, call10.cacheWriteShortTokens)
        assertEquals(1023L, call10.outputTokens)
    }

    @Test fun embeddingAndRerankUsage() {
        val embedding = parse("""{"prompt_tokens":31,"completion_tokens":0,"total_tokens":31}""", inclusiveInput = true)
        assertEquals(31L, embedding.inputTokens)
        assertEquals(0L, embedding.outputTokens)
        assertEquals(31L, embedding.totalTokens)

        val rerank = parse(
            """{"prompt_tokens":4998,"completion_tokens":0,"total_tokens":4998,"prompt_tokens_details":{"cached_tokens":0,"text_tokens":0,"audio_tokens":0,"image_tokens":0},"completion_tokens_details":{"text_tokens":0,"audio_tokens":0,"image_tokens":0,"reasoning_tokens":0},"input_tokens":0,"output_tokens":0,"input_tokens_details":null,"claude_cache_creation_5_m_tokens":0,"claude_cache_creation_1_h_tokens":0}""",
            inclusiveInput = true
        )
        assertEquals(4998L, rerank.inputTokens)
        assertEquals(0L, rerank.outputTokens)
        assertEquals(0L, rerank.cacheReadTokens)
        assertEquals(0L, rerank.cacheWriteTokens)
        assertEquals(0L, rerank.cacheWriteShortTokens)
        assertEquals(0L, rerank.cacheWriteLongTokens)
        assertEquals(0L, rerank.reasoningTokens)
    }

    @Test fun openAiCompatSampleIgnoresMoneyFields() {
        val b = parse(
            """{"completion_tokens":254,"completion_tokens_details":{"reasoning_tokens":239},"cost":0.0001647,"cost_details":{"cache_read":0,"cache_write":0,"output":0.0001524,"uncached_input":0.000012299999999999999},"prompt_tokens":82,"prompt_tokens_details":{"cached_tokens":0},"total_tokens":336}""",
            inclusiveInput = true
        )
        assertEquals(82L, b.inputTokens)
        assertEquals(254L, b.outputTokens)
        assertEquals(0L, b.cacheReadTokens)
        assertNull(b.cacheWriteTokens)
        assertEquals(239L, b.reasoningTokens)
        assertEquals(336L, b.totalTokens)
    }

    @Test fun geminiCachedAndThoughts() {
        val b = parse(
            """{"promptTokenCount":100,"cachedContentTokenCount":40,"candidatesTokenCount":20,"thoughtsTokenCount":50,"totalTokenCount":170}""",
            inclusiveInput = true
        )
        assertEquals(60L, b.inputTokens)
        assertEquals(70L, b.outputTokens)
        assertEquals(40L, b.cacheReadTokens)
        assertEquals(50L, b.reasoningTokens)
        assertEquals(170L, b.totalTokens)
    }

    @Test fun relayAliasesAndDeepSeekCacheHit() {
        val relay = parse(
            """{"prompt_tokens":100,"completion_tokens":10,"prompt_tokens_details":{"cached_tokens":30},"claude_cache_creation_5_m_tokens":10,"claude_cache_creation_1_h_tokens":20}""",
            inclusiveInput = true
        )
        assertEquals(40L, relay.inputTokens)
        assertEquals(30L, relay.cacheReadTokens)
        assertEquals(30L, relay.cacheWriteTokens)
        assertEquals(10L, relay.cacheWriteShortTokens)
        assertEquals(20L, relay.cacheWriteLongTokens)

        val deepSeek = parse(
            """{"prompt_tokens":100,"completion_tokens":10,"prompt_cache_hit_tokens":60}""",
            inclusiveInput = true
        )
        assertEquals(40L, deepSeek.inputTokens)
        assertEquals(60L, deepSeek.cacheReadTokens)
        assertNull(deepSeek.cacheWriteTokens)
    }

    @Test fun streamingMergeKeepsLatestOutputAndEarlierInput() {
        val start = parse(
            """{"input_tokens":2,"cache_creation_input_tokens":5290,"cache_read_input_tokens":0,"cache_creation":{"ephemeral_5m_input_tokens":5290,"ephemeral_1h_input_tokens":0},"output_tokens":6}""",
            inclusiveInput = false
        )
        val delta = parse(
            """{"input_tokens":2,"cache_creation_input_tokens":5290,"cache_read_input_tokens":0,"output_tokens":702,"output_tokens_details":{"thinking_tokens":409}}""",
            inclusiveInput = false
        )
        val merged = start.merge(delta)
        assertEquals(2L, merged.inputTokens)
        assertEquals(702L, merged.outputTokens)
        assertEquals(5290L, merged.cacheWriteShortTokens)
        assertEquals(409L, merged.reasoningTokens)
        assertFalse(merged.hasUsage.not())
    }

    @Test fun envelopeExtractsResponseMetaAcrossDialects() {
        val claudeStart = Json.parseToJsonElement(
            """{"type":"message_start","message":{"id":"msg_1","model":"claude-haiku-5-5","usage":{"input_tokens":2}}}"""
        ).jsonObject
        assertEquals("msg_1", UsageEnvelope.responseId(claudeStart))
        assertEquals("claude-haiku-5-5", UsageEnvelope.responseModel(claudeStart))

        val responsesCompleted = Json.parseToJsonElement(
            """{"type":"response.completed","response":{"id":"resp_1","model":"gpt-6.3-astra","status":"completed","usage":{"input_tokens":1}}}"""
        ).jsonObject
        assertEquals("resp_1", UsageEnvelope.responseId(responsesCompleted))
        assertEquals("gpt-6.3-astra", UsageEnvelope.responseModel(responsesCompleted))
        assertEquals("completed", UsageEnvelope.finishReason(responsesCompleted))
        assertTrue(UsageEnvelope.usage(responsesCompleted) != null)

        val openAiChunk = Json.parseToJsonElement(
            """{"id":"chatcmpl-1","model":"deepseek-flash","choices":[{"delta":{},"finish_reason":"stop"}]}"""
        ).jsonObject
        assertEquals("deepseek-flash", UsageEnvelope.responseModel(openAiChunk))
        assertEquals("stop", UsageEnvelope.finishReason(openAiChunk))
    }
}
