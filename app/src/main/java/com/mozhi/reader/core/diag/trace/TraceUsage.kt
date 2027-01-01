package com.mozhi.reader.core.diag.trace

import com.mozhi.reader.core.usage.UsageBreakdownParser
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
        val responseId: String?,
        val hasToolCalls: Boolean = false
    )

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private val RESPONSE_TOOL_ITEM_TYPES = setOf("response.output_item.added", "response.output_item.done")

    fun parse(text: String, streaming: Boolean): Parsed {
        if (text.isBlank()) return Parsed(null, null, null)
        if (!streaming) {
            val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            return root?.let(::parseRoot) ?: Parsed(null, null, null)
        }
        var usage: JsonObject? = null
        var finishReason: String? = null
        var responseId: String? = null
        var hasToolCalls = false
        text.lineSequence().forEach { line ->
            val payload = line.trim().removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]" || payload.startsWith("event:")) return@forEach
            val root = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
                ?: return@forEach
            val parsed = parseRoot(root)
            usage = merge(usage, parsed.usage)
            finishReason = parsed.finishReason ?: finishReason
            responseId = parsed.responseId ?: responseId
            hasToolCalls = hasToolCalls || parsed.hasToolCalls
        }
        return Parsed(usage, finishReason, responseId, hasToolCalls)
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
        return Parsed(usage, finish, id, hasToolCalls(root))
    }

    /** Whether this response asked the model to call tools, across all supported wire dialects. */
    private fun hasToolCalls(root: JsonObject): Boolean {
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        if (choice != null) {
            if (choice.string("finish_reason")?.let { it in setOf("tool_calls", "function_call") } == true) return true
            val calls = (choice["delta"] as? JsonObject)?.get("tool_calls")
                ?: (choice["message"] as? JsonObject)?.get("tool_calls")
            if (calls is JsonArray && calls.isNotEmpty()) return true
        }
        if (root.string("type") == "content_block_start" &&
            (root["content_block"] as? JsonObject)?.string("type") == "tool_use"
        ) return true
        val content = (root["content"] as? JsonArray)
            ?: ((root["message"] as? JsonObject)?.get("content") as? JsonArray)
        if (content?.any { (it as? JsonObject)?.string("type") == "tool_use" } == true) return true
        val stopReason = (root["delta"] as? JsonObject)?.string("stop_reason")
            ?: root.string("stop_reason")
        if (stopReason == "tool_use") return true
        val candidates = root["candidates"] as? JsonArray
        if (candidates != null) {
            for (candidate in candidates) {
                val parts = ((candidate as? JsonObject)?.get("content") as? JsonObject)?.get("parts") as? JsonArray
                if (parts?.any { part ->
                        val obj = part as? JsonObject ?: return@any false
                        obj.containsKey("functionCall") || obj.containsKey("function_call")
                    } == true) return true
            }
        }
        if (root.string("type")?.let { it in RESPONSE_TOOL_ITEM_TYPES } == true &&
            (root["item"] as? JsonObject)?.string("type") == "function_call"
        ) return true
        val outputs = listOfNotNull(
            root["output"] as? JsonArray,
            (root["response"] as? JsonObject)?.get("output") as? JsonArray
        )
        if (outputs.any { output -> output.any { (it as? JsonObject)?.string("type") == "function_call" } }) return true
        return false
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull()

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
        return TraceUsageSummary(
            inputTokens = UsageBreakdownParser.rawInput(usage),
            outputTokens = UsageBreakdownParser.rawOutput(usage),
            cachedTokens = UsageBreakdownParser.cacheRead(usage),
            cacheCreationTokens = UsageBreakdownParser.cacheWriteTotal(usage),
            reasoningTokens = UsageBreakdownParser.reasoning(usage)
        )
    }

    fun hasUsage(usage: JsonObject?): Boolean = usage != null && usage.isNotEmpty()
}

private fun JsonPrimitive.contentOrNull(): String? = if (this is JsonNull) null else content
