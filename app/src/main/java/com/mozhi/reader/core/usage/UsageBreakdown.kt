package com.mozhi.reader.core.usage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Normalized, billable token buckets extracted from one provider usage object.
 *
 * - [inputTokens] 未缓存输入（按输入单价计费的部分）
 * - [outputTokens] 输出（含 reasoning / thinking，按输出单价计费）
 * - [cacheReadTokens] 读缓存
 * - [cacheWriteTokens] 写缓存总量；[cacheWriteShortTokens] 短 TTL（Claude 5m / Responses 30m），
 *   [cacheWriteLongTokens] 长 TTL（Claude 1h / Responses 12h）
 * - [reasoningTokens] 推理 token（已包含在 [outputTokens] 里，仅用于展示）
 *
 * null 表示服务商没有返回该字段，绝不猜测。
 */
data class UsageBreakdown(
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val cacheReadTokens: Long? = null,
    val cacheWriteTokens: Long? = null,
    val cacheWriteShortTokens: Long? = null,
    val cacheWriteLongTokens: Long? = null,
    val reasoningTokens: Long? = null,
    val totalTokens: Long? = null,
    val rawUsageJson: String? = null
) {
    val hasUsage: Boolean
        get() = inputTokens != null || outputTokens != null || cacheReadTokens != null ||
            cacheWriteTokens != null || reasoningTokens != null || totalTokens != null

    /** Streaming events later in the stream are authoritative: incoming non-null fields win. */
    fun merge(incoming: UsageBreakdown?): UsageBreakdown {
        if (incoming == null) return this
        return UsageBreakdown(
            inputTokens = incoming.inputTokens ?: inputTokens,
            outputTokens = incoming.outputTokens ?: outputTokens,
            cacheReadTokens = incoming.cacheReadTokens ?: cacheReadTokens,
            cacheWriteTokens = incoming.cacheWriteTokens ?: cacheWriteTokens,
            cacheWriteShortTokens = incoming.cacheWriteShortTokens ?: cacheWriteShortTokens,
            cacheWriteLongTokens = incoming.cacheWriteLongTokens ?: cacheWriteLongTokens,
            reasoningTokens = incoming.reasoningTokens ?: reasoningTokens,
            totalTokens = incoming.totalTokens ?: totalTokens,
            rawUsageJson = incoming.rawUsageJson ?: rawUsageJson
        )
    }

    /** Adds token buckets across multiple HTTP requests (e.g. Gemini batch embedding). */
    fun plus(other: UsageBreakdown?): UsageBreakdown {
        if (other == null) return this
        fun sum(a: Long?, b: Long?): Long? = when {
            a == null -> b
            b == null -> a
            else -> a + b
        }
        return UsageBreakdown(
            inputTokens = sum(inputTokens, other.inputTokens),
            outputTokens = sum(outputTokens, other.outputTokens),
            cacheReadTokens = sum(cacheReadTokens, other.cacheReadTokens),
            cacheWriteTokens = sum(cacheWriteTokens, other.cacheWriteTokens),
            cacheWriteShortTokens = sum(cacheWriteShortTokens, other.cacheWriteShortTokens),
            cacheWriteLongTokens = sum(cacheWriteLongTokens, other.cacheWriteLongTokens),
            reasoningTokens = sum(reasoningTokens, other.reasoningTokens),
            totalTokens = sum(totalTokens, other.totalTokens),
            rawUsageJson = other.rawUsageJson ?: rawUsageJson
        )
    }

    companion object {
        val Empty = UsageBreakdown()
    }
}

/** Extracts token buckets from provider usage objects across dialects and relay aliases. */
object UsageBreakdownParser {

    /**
     * @param inclusiveInput true when the raw input count already includes cached tokens
     * (OpenAI chat/completions, OpenAI Responses, Gemini, embeddings, rerank); false for native
     * Claude Messages where `input_tokens` excludes cache read/creation.
     */
    fun parse(usage: JsonObject, inclusiveInput: Boolean): UsageBreakdown {
        val cacheRead = cacheRead(usage)
        val writeTotal = cacheWriteTotal(usage)
        val writeShortRaw = cacheWriteShort(usage)
        val writeLongRaw = cacheWriteLong(usage)
        val hasSplit = writeShortRaw != null || writeLongRaw != null
        val writeShort = when {
            hasSplit -> writeShortRaw ?: 0L
            writeTotal != null -> writeTotal
            else -> null
        }
        val writeLong = if (hasSplit) writeLongRaw ?: 0L else null
        val writeTotalFinal = writeTotal ?: if (hasSplit) (writeShort ?: 0L) + (writeLong ?: 0L) else null

        val reasoning = reasoning(usage)
        val rawOutput = rawOutput(usage)
        val thoughts = directLong(usage, "thoughtsTokenCount")
        val output = when {
            rawOutput == null -> thoughts
            // Gemini 的 candidatesTokenCount 不含 thoughts，而 thinking 按输出计费。
            thoughts != null && directLong(usage, "candidatesTokenCount") != null -> rawOutput + thoughts
            else -> rawOutput
        }
        val rawInput = rawInput(usage)
        val input = when {
            rawInput == null -> null
            inclusiveInput -> (rawInput - (cacheRead ?: 0L) - (writeTotalFinal ?: 0L)).coerceAtLeast(0L)
            else -> rawInput
        }
        return UsageBreakdown(
            inputTokens = input,
            outputTokens = output,
            cacheReadTokens = cacheRead,
            cacheWriteTokens = writeTotalFinal,
            cacheWriteShortTokens = writeShort,
            cacheWriteLongTokens = writeLong,
            reasoningTokens = reasoning,
            totalTokens = directLong(usage, "total_tokens") ?: directLong(usage, "totalTokenCount"),
            rawUsageJson = usage.toString()
        )
    }

    /** Raw provider-reported input count (includes cached subsets for inclusive dialects). */
    fun rawInput(usage: JsonObject): Long? =
        directLong(usage, "prompt_tokens")
            ?: directLong(usage, "input_tokens")
            ?: directLong(usage, "promptTokenCount")

    /** Raw provider-reported output count (Gemini candidates only, excluding thoughts). */
    fun rawOutput(usage: JsonObject): Long? =
        directLong(usage, "completion_tokens")
            ?: directLong(usage, "output_tokens")
            ?: directLong(usage, "candidatesTokenCount")

    fun cacheRead(usage: JsonObject): Long? =
        directLong(usage, "cache_read_input_tokens")
            ?: nestedLong(usage, "prompt_tokens_details", "cached_tokens")
            ?: nestedLong(usage, "input_tokens_details", "cached_tokens")
            ?: directLong(usage, "cached_tokens")
            ?: directLong(usage, "cachedContentTokenCount")
            ?: directLong(usage, "prompt_cache_hit_tokens")
            ?: directLong(usage, "cache_read_tokens")

    fun cacheWriteTotal(usage: JsonObject): Long? {
        directLong(usage, "cache_creation_input_tokens")?.let { return it }
        directLong(usage, "cache_write_tokens")?.let { return it }
        directLong(usage, "cache_creation_tokens")?.let { return it }
        nestedLong(usage, "prompt_tokens_details", "cache_creation_tokens")?.let { return it }
        nestedLong(usage, "input_tokens_details", "cache_write_tokens")?.let { return it }
        val relayShort = directLong(usage, "claude_cache_creation_5_m_tokens")
        val relayLong = directLong(usage, "claude_cache_creation_1_h_tokens")
        return if (relayShort != null || relayLong != null) (relayShort ?: 0L) + (relayLong ?: 0L) else null
    }

    fun cacheWriteShort(usage: JsonObject): Long? =
        nestedLong(usage, "cache_creation", "ephemeral_5m_input_tokens")
            ?: nestedLong(usage, "input_tokens_details", "cache_write_tokens_details", "ttl_30m_tokens")
            ?: directLong(usage, "claude_cache_creation_5_m_tokens")
            ?: directLong(usage, "cache_creation_5m_tokens")

    fun cacheWriteLong(usage: JsonObject): Long? =
        nestedLong(usage, "cache_creation", "ephemeral_1h_input_tokens")
            ?: nestedLong(usage, "input_tokens_details", "cache_write_tokens_details", "ttl_12h_tokens")
            ?: directLong(usage, "claude_cache_creation_1_h_tokens")
            ?: directLong(usage, "cache_creation_1h_tokens")

    fun reasoning(usage: JsonObject): Long? =
        nestedLong(usage, "output_tokens_details", "thinking_tokens")
            ?: nestedLong(usage, "completion_tokens_details", "reasoning_tokens")
            ?: nestedLong(usage, "output_tokens_details", "reasoning_tokens")
            ?: directLong(usage, "thoughtsTokenCount")
            ?: directLong(usage, "reasoning_tokens")
}

/** Response identifiers extracted alongside usage for reconciliation and display. */
data class ResponseMeta(
    val responseModel: String? = null,
    val responseId: String? = null,
    val finishReason: String? = null,
    val requestId: String? = null
)

/** Finds usage / finishReason / responseId / model in a response root or SSE event payload. */
object UsageEnvelope {
    fun usage(root: JsonObject): JsonObject? =
        (root["usage"] as? JsonObject)
            ?: ((root["message"] as? JsonObject)?.get("usage") as? JsonObject)
            ?: ((root["response"] as? JsonObject)?.get("usage") as? JsonObject)
            ?: (root["usageMetadata"] as? JsonObject)

    fun responseId(root: JsonObject): String? =
        string(root["id"])
            ?: ((root["response"] as? JsonObject)?.get("id")?.let(::string))
            ?: ((root["message"] as? JsonObject)?.get("id")?.let(::string))
            ?: string(root["responseId"])

    fun responseModel(root: JsonObject): String? =
        string(root["model"])
            ?: string(root["modelVersion"])
            ?: ((root["message"] as? JsonObject)?.get("model")?.let(::string))
            ?: ((root["response"] as? JsonObject)?.get("model")?.let(::string))

    fun finishReason(root: JsonObject): String? =
        (root["choices"] as? JsonArray)?.firstOrNull()
            ?.let { it as? JsonObject }
            ?.let { string(it["finish_reason"]) }
            ?: string(root["finish_reason"])
            ?: ((root["delta"] as? JsonObject)?.let { string(it["stop_reason"]) })
            ?: ((root["message"] as? JsonObject)?.let { string(it["stop_reason"]) })
            ?: string(root["stop_reason"])
            ?: (root["candidates"] as? JsonArray)?.firstOrNull()
                ?.let { it as? JsonObject }
                ?.let { string(it["finishReason"]) }
            ?: ((root["response"] as? JsonObject)?.let {
                string(it["status"]) ?: ((it["incomplete_details"] as? JsonObject)?.let { d -> string(d["reason"]) })
            })
            ?: string(root["status"])

    private fun string(element: JsonElement?): String? =
        (element as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
}

private fun directLong(obj: JsonObject, key: String): Long? =
    (obj[key] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }

private fun nestedLong(obj: JsonObject, vararg path: String): Long? {
    var current: JsonElement = obj
    for (key in path) {
        current = (current as? JsonObject)?.get(key) ?: return null
    }
    return (current as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
}
