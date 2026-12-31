package com.mozhi.reader.core.diag.trace

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * 从原始响应里提取 usage/finishReason/responseId。刻意不复用 ChatUsage：
 * 后者会把缓存 token 合并进 input，成本分析需要保留原始拆分。
 */
object TraceUsageParser {
    data class Parsed(
        val usage: JsonObject?,
        val finishReason: String?,
        val responseId: String?
    )

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    fun parse(text: String, streaming: Boolean): Parsed {
        if (text.isBlank()) return Parsed(null, null, null)
        if (!streaming) {
            val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            return root?.let(::parseRoot) ?: Parsed(null, null, null)
        }
        var usage: JsonObject? = null
        var finishReason: String? = null
        var responseId: String? = null
        text.lineSequence().forEach { line ->
            val payload = line.trim().removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]" || payload.startsWith("event:")) return@forEach
            val root = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
                ?: return@forEach
            val parsed = parseRoot(root)
            usage = merge(usage, parsed.usage)
            finishReason = parsed.finishReason ?: finishReason
            responseId = parsed.responseId ?: responseId
        }
        return Parsed(usage, finishReason, responseId)
    }

    private fun parseRoot(root: JsonObject): Parsed {
        val usage = (root["usage"] as? JsonObject)
            ?: ((root["message"] as? JsonObject)?.get("usage") as? JsonObject)
            ?: ((root["response"] as? JsonObject)?.get("usage") as? JsonObject)
            ?: (root["usageMetadata"] as? JsonObject)
        val finish = (root["choices"] as? JsonArray)?.firstOrNull()
            ?.let { it as? JsonObject }
            ?.let { (it["finish_reason"] as? JsonPrimitive)?.contentOrNull() }
            ?: (root["finish_reason"] as? JsonPrimitive)?.contentOrNull()
            ?: (root["delta"] as? JsonObject)?.let { (it["stop_reason"] as? JsonPrimitive)?.contentOrNull() }
            ?: (root["message"] as? JsonObject)?.let { (it["stop_reason"] as? JsonPrimitive)?.contentOrNull() }
            ?: (root["stop_reason"] as? JsonPrimitive)?.contentOrNull()
            ?: (root["candidates"] as? JsonArray)?.firstOrNull()
                ?.let { it as? JsonObject }
                ?.let { (it["finishReason"] as? JsonPrimitive)?.contentOrNull() }
            ?: (root["response"] as? JsonObject)?.let {
                (it["status"] as? JsonPrimitive)?.contentOrNull()
            }
        val id = (root["id"] as? JsonPrimitive)?.contentOrNull()
            ?: (root["response"] as? JsonObject)?.let { (it["id"] as? JsonPrimitive)?.contentOrNull() }
            ?: (root["message"] as? JsonObject)?.let { (it["id"] as? JsonPrimitive)?.contentOrNull() }
            ?: (root["responseId"] as? JsonPrimitive)?.contentOrNull()
        return Parsed(usage, finish, id)
    }

    private fun merge(base: JsonObject?, incoming: JsonObject?): JsonObject? {
        if (base == null) return incoming
        if (incoming == null) return base
        val merged = base.toMutableMap()
        incoming.forEach { (key, value) ->
            val existing = merged[key]
            merged[key] = if (existing is JsonObject && value is JsonObject) {
                merge(existing, value) ?: value
            } else {
                value
            }
        }
        return JsonObject(merged)
    }

    fun summarize(usage: JsonObject?): TraceUsageSummary {
        if (usage == null) return TraceUsageSummary()
        fun direct(key: String): Long? =
            (usage[key] as? JsonPrimitive)?.longOrNull
        fun nested(parent: String, key: String): Long? =
            (usage[parent] as? JsonObject)?.let { (it[key] as? JsonPrimitive)?.longOrNull }
        val input = direct("prompt_tokens")
            ?: direct("input_tokens")
            ?: direct("promptTokenCount")
        val output = direct("completion_tokens")
            ?: direct("output_tokens")
            ?: direct("candidatesTokenCount")
        val cached = nested("prompt_tokens_details", "cached_tokens")
            ?: nested("input_tokens_details", "cached_tokens")
            ?: direct("cache_read_input_tokens")
            ?: direct("cachedContentTokenCount")
            ?: direct("prompt_cache_hit_tokens")
            ?: direct("cached_tokens")
        val cacheCreation = direct("cache_creation_input_tokens")
        val reasoning = nested("completion_tokens_details", "reasoning_tokens")
            ?: nested("output_tokens_details", "reasoning_tokens")
            ?: direct("thoughtsTokenCount")
            ?: direct("reasoning_tokens")
        return TraceUsageSummary(input, output, cached, cacheCreation, reasoning)
    }

    fun hasUsage(usage: JsonObject?): Boolean = usage != null && usage.isNotEmpty()
}

private fun JsonPrimitive.contentOrNull(): String? = if (this is JsonNull) null else content
