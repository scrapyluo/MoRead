package com.mozhi.reader.core.datastore

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where a usage line is displayed; each context has its own field selection. */
enum class UsageDisplayContext {
    TOOL_CALL, ANSWER, TRANSLATE, ASK, ANALYZE, PARAGRAPH
}

enum class UsageDisplayField {
    MODEL, COST, TOKENS
}

/** Which fields a usage line shows for one context. Defaults: model + cost on, token detail off. */
@Serializable
data class UsageFieldSelection(
    val model: Boolean = true,
    val cost: Boolean = true,
    val tokens: Boolean = false
) {
    fun shows(field: UsageDisplayField): Boolean = when (field) {
        UsageDisplayField.MODEL -> model
        UsageDisplayField.COST -> cost
        UsageDisplayField.TOKENS -> tokens
    }

    fun with(field: UsageDisplayField, enabled: Boolean): UsageFieldSelection = when (field) {
        UsageDisplayField.MODEL -> copy(model = enabled)
        UsageDisplayField.COST -> copy(cost = enabled)
        UsageDisplayField.TOKENS -> copy(tokens = enabled)
    }
}

@Serializable
data class UsageDisplaySettings(
    val toolCall: UsageFieldSelection = UsageFieldSelection(),
    val answer: UsageFieldSelection = UsageFieldSelection(),
    val translate: UsageFieldSelection = UsageFieldSelection(),
    val ask: UsageFieldSelection = UsageFieldSelection(),
    val analyze: UsageFieldSelection = UsageFieldSelection(),
    val paragraph: UsageFieldSelection = UsageFieldSelection()
) {
    fun selectionFor(context: UsageDisplayContext): UsageFieldSelection = when (context) {
        UsageDisplayContext.TOOL_CALL -> toolCall
        UsageDisplayContext.ANSWER -> answer
        UsageDisplayContext.TRANSLATE -> translate
        UsageDisplayContext.ASK -> ask
        UsageDisplayContext.ANALYZE -> analyze
        UsageDisplayContext.PARAGRAPH -> paragraph
    }

    fun with(context: UsageDisplayContext, selection: UsageFieldSelection): UsageDisplaySettings =
        when (context) {
            UsageDisplayContext.TOOL_CALL -> copy(toolCall = selection)
            UsageDisplayContext.ANSWER -> copy(answer = selection)
            UsageDisplayContext.TRANSLATE -> copy(translate = selection)
            UsageDisplayContext.ASK -> copy(ask = selection)
            UsageDisplayContext.ANALYZE -> copy(analyze = selection)
            UsageDisplayContext.PARAGRAPH -> copy(paragraph = selection)
        }

    fun withField(context: UsageDisplayContext, field: UsageDisplayField, enabled: Boolean): UsageDisplaySettings =
        with(context, selectionFor(context).with(field, enabled))

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun decode(raw: String?): UsageDisplaySettings =
            raw?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() }
                ?: UsageDisplaySettings()

        fun encode(value: UsageDisplaySettings): String = json.encodeToString(serializer(), value)

        /** Old companion_token_usage=true maps to ANSWER also showing token details. */
        fun migrate(legacyTokenUsage: Boolean, raw: String?): UsageDisplaySettings {
            if (!raw.isNullOrBlank()) return decode(raw)
            return if (legacyTokenUsage) {
                UsageDisplaySettings(answer = UsageFieldSelection(tokens = true))
            } else {
                UsageDisplaySettings()
            }
        }
    }
}
