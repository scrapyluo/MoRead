package com.mozhi.reader.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * 内置系统提示词的覆盖值。只保存与默认模板不同的条目；
 * 存在现有 reader_settings DataStore 中，因此会自动进入备份/恢复包。
 */
@Singleton
class SystemPromptStore @Inject constructor(
    private val dataStore: DataStore<Preferences>
) {
    val overrides: Flow<Map<String, String>> = dataStore.data.map { preferences ->
        decode(preferences[KEY])
    }

    suspend fun current(): Map<String, String> = overrides.first()

    /**
     * 保存覆盖值。传入 [defaultTemplate] 时，与默认模板相同的内容会被视为“恢复默认”，
     * 避免把未修改的文本误标成自定义。
     */
    suspend fun save(id: String, template: String, defaultTemplate: String? = null) {
        val clean = template.trim()
        require(clean.isNotBlank()) { "提示词不能为空" }
        dataStore.edit { preferences ->
            val next = decode(preferences[KEY]).toMutableMap()
            if (defaultTemplate != null && clean == defaultTemplate.trim()) {
                next.remove(id)
            } else {
                next[id] = clean
            }
            write(preferences, next)
        }
    }

    suspend fun reset(id: String) {
        dataStore.edit { preferences ->
            val next = decode(preferences[KEY]).toMutableMap()
            next.remove(id)
            write(preferences, next)
        }
    }

    suspend fun resetAll() {
        dataStore.edit { preferences -> preferences.remove(KEY) }
    }

    private fun write(preferences: MutablePreferences, values: Map<String, String>) {
        if (values.isEmpty()) preferences.remove(KEY)
        else preferences[KEY] = JSON.encodeToString(SERIALIZER, values)
    }

    private fun decode(raw: String?): Map<String, String> = raw
        ?.takeIf(String::isNotBlank)
        ?.let { encoded ->
            runCatching { JSON.decodeFromString(SERIALIZER, encoded) }.getOrNull()
        }
        .orEmpty()

    companion object {
        private val KEY = stringPreferencesKey("system_prompt_overrides_v1")
        private val SERIALIZER = MapSerializer(String.serializer(), String.serializer())
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
