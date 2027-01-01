package com.mozhi.reader.core.usage

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * JSON codec for the extra round ids attached to a persisted message
 * ([com.mozhi.reader.core.database.entity.MessageEntity.relatedRoundIdsJson]).
 * Order is preserved and duplicates are dropped; null/blank/garbage decodes to an empty list.
 */
object RelatedRoundIds {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(String.serializer())

    fun decode(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val parsed = runCatching { json.decodeFromString(serializer, raw) }.getOrNull()
            ?: return emptyList()
        return parsed.map(String::trim).filter(String::isNotEmpty).distinct()
    }

    /** Returns null when there is nothing to store (keeps the column null for legacy rows). */
    fun encode(ids: Collection<String>): String? {
        val clean = ids.map(String::trim).filter(String::isNotEmpty).distinct()
        return clean.takeIf { it.isNotEmpty() }?.let { json.encodeToString(serializer, it) }
    }

    fun append(raw: String?, roundId: String): String? = encode(decode(raw) + roundId)
}
