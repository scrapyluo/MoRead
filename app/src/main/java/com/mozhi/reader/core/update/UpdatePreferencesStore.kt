package com.mozhi.reader.core.update

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Singleton
class UpdatePreferencesStore @Inject constructor(
    private val dataStore: DataStore<Preferences>
) {
    val autoCheck: Flow<Boolean> = dataStore.data.map { it[AUTO_CHECK] ?: true }

    suspend fun setAutoCheck(enabled: Boolean) {
        dataStore.edit { it[AUTO_CHECK] = enabled }
    }

    private companion object {
        val AUTO_CHECK = booleanPreferencesKey("update_auto_check")
    }
}
