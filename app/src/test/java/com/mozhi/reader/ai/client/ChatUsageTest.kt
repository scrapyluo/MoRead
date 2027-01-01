package com.mozhi.reader.ai.client

import org.junit.Assert.*
import org.junit.Test

class ChatUsageTest {
    @Test fun cumulativeClaudeUsageKeepsCachedInputAndNeverAddsOutputTwice() {
        var now = 0L
        val usage = ChatUsageAccumulator { now }
        usage.accept(parseChatUsage("""{"message":{"usage":{"input_tokens":25,"cache_read_input_tokens":100,"cache_creation_input_tokens":50,"output_tokens":1}}}""", ApiDialect.CLAUDE)!!)
        usage.accept(parseChatUsage("""{"usage":{"output_tokens":42}}""", ApiDialect.CLAUDE)!!)
        usage.accept(parseChatUsage("""{"usage":{"output_tokens":42}}""", ApiDialect.CLAUDE)!!)
        now = 2_000_000_000L
        assertEquals(175L, usage.inputTokens)
        assertEquals(42L, usage.outputTokens)
        assertEquals(217, usage.totalTokens)
        assertEquals(2000L, usage.elapsedMillis())
        val breakdown = usage.breakdown!!
        assertEquals(25L, breakdown.inputTokens)
        assertEquals(42L, breakdown.outputTokens)
        assertEquals(100L, breakdown.cacheReadTokens)
        assertEquals(50L, breakdown.cacheWriteTokens)
        assertEquals(50L, breakdown.cacheWriteShortTokens)
        assertNull(breakdown.cacheWriteLongTokens)
    }

    @Test fun usageOnlyOpenAiAndResponsesEventsAreRead() {
        val openAi = parseChatUsage("""{"choices":[],"usage":{"prompt_tokens":100,"completion_tokens":20,"total_tokens":120}}""", ApiDialect.OPENAI)!!
        assertEquals(100L, openAi.inputTokens)
        assertEquals(20L, openAi.outputTokens)
        assertEquals(120L, openAi.totalTokens)
        assertEquals(100L, openAi.breakdown!!.inputTokens)

        val responses = parseChatUsage("""{"response":{"usage":{"input_tokens":100,"output_tokens":20,"total_tokens":120}}}""", ApiDialect.OPENAI_RESPONSES)!!
        assertEquals(100L, responses.inputTokens)
        assertEquals(20L, responses.outputTokens)
        assertEquals(120L, responses.totalTokens)
        assertEquals(100L, responses.breakdown!!.inputTokens)
    }

    @Test fun geminiIncludesReportedThinkingTokensAndMissingUsageStaysUnknown() {
        val gemini = parseChatUsage("""{"usageMetadata":{"promptTokenCount":100,"candidatesTokenCount":20,"thoughtsTokenCount":50,"totalTokenCount":170}}""", ApiDialect.GEMINI)!!
        assertEquals(100L, gemini.inputTokens)
        assertEquals(70L, gemini.outputTokens)
        assertEquals(170L, gemini.totalTokens)
        assertEquals(50L, gemini.breakdown!!.reasoningTokens)
        assertEquals(70L, gemini.breakdown!!.outputTokens)

        assertNull(parseChatUsage("""{"choices":[],"usage":{}}""", ApiDialect.OPENAI))
        assertNull(parseChatUsage("""{"usage":{"prompt_tokens":-1}}""", ApiDialect.OPENAI))
        assertNull(ChatUsageAccumulator().totalTokens)
    }

    @Test fun eventParserAlsoReadsResponseIdentityWithoutUsage() {
        val event = parseChatUsageEvent(
            """{"id":"chatcmpl-1","model":"deepseek-flash","choices":[{"delta":{},"finish_reason":"stop"}]}""",
            ApiDialect.OPENAI
        )!!
        assertNull(event.usage)
        assertEquals("deepseek-flash", event.responseModel)
        assertEquals("chatcmpl-1", event.responseId)
        assertEquals("stop", event.finishReason)
    }
}
