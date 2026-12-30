package com.mozhi.reader.ai.client

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Claude 5.x 自适应思考请求编码：adaptive / 旧版 enabled / 自动重试判定。 */
class ClaudeThinkingRequestTest {

    private val message = ChatMessage(role = ChatRole.USER, content = "你好")

    private fun payload(model: String, options: ChatOptions): JsonObject =
        ClaudeClient("https://api.anthropic.com", "key", model, OkHttpClient())
            .buildPayload(listOf(message), emptyList(), options, stream = false)

    @Test
    fun claude5UsesAdaptiveThinkingWithEffort() {
        val body = payload("claude-haiku-5-5", ChatOptions(reasoning = ReasoningEffort.HIGH))
        val thinking = body.getValue("thinking").jsonObject
        assertEquals("adaptive", thinking.getValue("type").jsonPrimitive.content)
        assertFalse(thinking.containsKey("budget_tokens"))
        assertEquals("high", body.getValue("output_config").jsonObject.getValue("effort").jsonPrimitive.content)
        assertEquals(16_384 + 2_048, body.getValue("max_tokens").jsonPrimitive.int)
    }

    @Test
    fun claude4KeepsLegacyEnabledThinking() {
        val body = payload("claude-sonnet-4-5-20250929", ChatOptions(reasoning = ReasoningEffort.HIGH))
        val thinking = body.getValue("thinking").jsonObject
        assertEquals("enabled", thinking.getValue("type").jsonPrimitive.content)
        assertEquals(16_384, thinking.getValue("budget_tokens").jsonPrimitive.int)
        assertFalse(body.containsKey("output_config"))
        assertEquals(16_384 + 2_048, body.getValue("max_tokens").jsonPrimitive.int)
    }

    @Test
    fun withoutReasoningNoThinkingFieldsAndTemperatureRemains() {
        val body = payload(
            "claude-haiku-5-5",
            ChatOptions(temperature = 0.5f, topP = 0.9f)
        )
        assertFalse(body.containsKey("thinking"))
        assertFalse(body.containsKey("output_config"))
        assertEquals(0.5f, body.getValue("temperature").jsonPrimitive.content.toFloat())
        assertEquals(0.9f, body.getValue("top_p").jsonPrimitive.content.toFloat())
    }

    @Test
    fun explicitThinkingModeOverridesModelNameDetection() {
        val forcedLegacy = payload(
            "claude-haiku-5-5",
            ChatOptions(reasoning = ReasoningEffort.LOW, claudeThinkingMode = ClaudeThinkingMode.ENABLED)
        )
        assertEquals("enabled", forcedLegacy.getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals(2_048, forcedLegacy.getValue("thinking").jsonObject.getValue("budget_tokens").jsonPrimitive.int)

        val forcedAdaptive = payload(
            "claude-sonnet-4-5-20250929",
            ChatOptions(reasoning = ReasoningEffort.MEDIUM, claudeThinkingMode = ClaudeThinkingMode.ADAPTIVE)
        )
        assertEquals("adaptive", forcedAdaptive.getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals("medium", forcedAdaptive.getValue("output_config").jsonObject.getValue("effort").jsonPrimitive.content)
    }

    @Test
    fun requiresAdaptiveThinkingMatchesOnlyClaude5Family() {
        listOf(
            "claude-haiku-5-5",
            "claude-sonnet-5",
            "claude-sonnet-5-5",
            "claude-opus-5-6",
            "claude-fable-5-2",
            "Claude Sonnet 5.6"
        ).forEach { assertTrue(it, requiresAdaptiveThinking(it)) }

        listOf(
            "claude-sonnet-4-5-20250929",
            "claude-opus-4-6",
            "claude-haiku-4-5",
            "claude-3-5-sonnet-20241022",
            "gpt-6.3-astra"
        ).forEach { assertFalse(it, requiresAdaptiveThinking(it)) }
    }

    @Test
    fun adaptiveThinkingErrorPredicateChecksCodeMessageAndReasoning() {
        val error = AiClientException.Http(
            400,
            "claude-haiku-5-5 requires adaptive thinking; omit thinking or use thinking.type=adaptive and output_config.effort"
        )
        assertTrue(isAdaptiveThinkingRequired(error, ChatOptions(reasoning = ReasoningEffort.LOW)))
        assertFalse(isAdaptiveThinkingRequired(error, ChatOptions(reasoning = null)))
        assertFalse(
            isAdaptiveThinkingRequired(
                AiClientException.Http(401, error.message),
                ChatOptions(reasoning = ReasoningEffort.LOW)
            )
        )
        assertFalse(
            isAdaptiveThinkingRequired(
                AiClientException.Http(400, "invalid tool schema"),
                ChatOptions(reasoning = ReasoningEffort.LOW)
            )
        )
    }

    @Test
    fun fromExtraJsonParsesThinkingMode() {
        val options = ChatOptions.fromExtraJson("""{"reasoning":"high","thinking_mode":"adaptive"}""")
        assertEquals(ReasoningEffort.HIGH, options.reasoning)
        assertEquals(ClaudeThinkingMode.ADAPTIVE, options.claudeThinkingMode)

        assertNull(ChatOptions.fromExtraJson("""{"thinking_mode":"unknown"}""").claudeThinkingMode)
        assertNull(ChatOptions.fromExtraJson("{}").claudeThinkingMode)
    }
}
