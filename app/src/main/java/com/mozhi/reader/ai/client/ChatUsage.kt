package com.mozhi.reader.ai.client

import com.mozhi.reader.core.usage.UsageBreakdown
import com.mozhi.reader.core.usage.UsageBreakdownParser
import com.mozhi.reader.core.usage.UsageEnvelope
import kotlinx.serialization.json.*

/** Usage plus response identity read from one SSE event or JSON response payload. */
internal data class ParsedUsageEvent(
    val usage: ChatDelta.Usage?,
    val responseModel: String? = null,
    val responseId: String? = null,
    val finishReason: String? = null
)

/**
 * Reads usage/meta from one SSE data payload or response line. Events without usage still carry
 * response id/model/finish_reason for the ledger, so this returns non-null whenever any of them
 * is present.
 */
internal fun parseChatUsageEvent(data: String, dialect: ApiDialect): ParsedUsageEvent? = runCatching {
    val root = AiJson.parseToJsonElement(data) as? JsonObject ?: return null
    val usage = UsageEnvelope.usage(root)?.let { parseUsageObject(it, dialect) }
    val parsed = ParsedUsageEvent(
        usage = usage,
        responseModel = UsageEnvelope.responseModel(root),
        responseId = UsageEnvelope.responseId(root),
        finishReason = UsageEnvelope.finishReason(root)
    )
    if (parsed.usage == null && parsed.responseModel == null && parsed.responseId == null &&
        parsed.finishReason == null
    ) {
        null
    } else {
        parsed
    }
}.getOrNull()

/** Read the usage-only SSE events too: they frequently contain no text or choices. */
internal fun parseChatUsage(data: String, dialect: ApiDialect): ChatDelta.Usage? =
    parseChatUsageEvent(data, dialect)?.usage

/** Parses one raw provider usage object into legacy totals plus the normalized breakdown. */
internal fun parseUsageObject(usage: JsonObject, dialect: ApiDialect): ChatDelta.Usage? {
    val breakdown = UsageBreakdownParser.parse(usage, inclusiveInput = dialect != ApiDialect.CLAUDE)
    if (!breakdown.hasUsage) return null
    fun count(key: String) = (usage[key] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
    fun sum(vararg values: Long?): Long? = values.filterNotNull().takeIf { it.isNotEmpty() }
        ?.fold(0L) { total, value -> Math.addExact(total, value) }
    val input = when (dialect) {
        ApiDialect.OPENAI -> count("prompt_tokens")
        ApiDialect.GEMINI -> count("promptTokenCount")
        ApiDialect.CLAUDE -> sum(count("input_tokens"), count("cache_read_input_tokens"), count("cache_creation_input_tokens"))
        else -> count("input_tokens")
    }
    val output = when (dialect) {
        ApiDialect.OPENAI -> count("completion_tokens")
        ApiDialect.GEMINI -> sum(count("candidatesTokenCount"), count("thoughtsTokenCount"))
        else -> count("output_tokens")
    }
    val total = if (dialect == ApiDialect.GEMINI) count("totalTokenCount") else count("total_tokens")
    return ChatDelta.Usage(input, output, total, breakdown)
}

internal class ChatUsageAccumulator(private val nanoTime: () -> Long = System::nanoTime) {
    private val started = nanoTime()
    var inputTokens: Long? = null; private set
    var outputTokens: Long? = null; private set
    var breakdown: UsageBreakdown? = null; private set
    private var reportedTotal: Long? = null
    fun accept(usage: ChatDelta.Usage) {
        usage.inputTokens?.let { inputTokens = it }
        usage.outputTokens?.let { outputTokens = it }
        usage.totalTokens?.let { reportedTotal = it }
        usage.breakdown?.let { breakdown = breakdown?.merge(it) ?: it }
    }
    val totalTokens: Int? get() = (reportedTotal ?: inputTokens?.let { input -> outputTokens?.let { input + it } })
        ?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
    fun elapsedMillis(): Long = ((nanoTime() - started) / 1_000_000).coerceAtLeast(1)
}
