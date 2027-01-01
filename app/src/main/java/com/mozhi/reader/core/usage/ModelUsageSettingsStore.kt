package com.mozhi.reader.core.usage

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Always-on by default; stored in the shared reader_settings DataStore. */
@Singleton
class ModelUsageSettingsStore @Inject constructor(
    private val dataStore: DataStore<Preferences>
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Hot-path volatile cache read by the recorder; backfilled from DataStore on start. */
    @Volatile
    var recordingEnabled: Boolean = true
        private set

    val enabled: Flow<Boolean> = dataStore.data
        .map { it[Keys.Enabled] ?: true }
        .distinctUntilChanged()

    init {
        scope.launch { enabled.collect { recordingEnabled = it } }
    }

    suspend fun setEnabled(value: Boolean) {
        recordingEnabled = value
        dataStore.edit { it[Keys.Enabled] = value }
    }

    private object Keys {
        val Enabled = booleanPreferencesKey("model_usage_enabled")
    }
}
