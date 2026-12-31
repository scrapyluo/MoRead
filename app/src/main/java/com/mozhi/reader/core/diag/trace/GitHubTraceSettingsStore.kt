package com.mozhi.reader.core.diag.trace

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mozhi.reader.core.security.ApiKeyStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first

data class GitHubTraceSettings(
    val owner: String = "",
    val repo: String = "",
    val branch: String = "",
    val pathPrefix: String = "traces"
) {
    val configured: Boolean get() = owner.isNotBlank() && repo.isNotBlank()
    val effectiveBranch: String get() = branch.ifBlank { "main" }
    val effectivePrefix: String get() = pathPrefix.trim().trim('/').ifBlank { "traces" }
}

@Singleton
class GitHubTraceSettingsStore @Inject constructor(
    @ApplicationContext context: Context,
    private val dataStore: DataStore<Preferences>,
    private val apiKeyStore: ApiKeyStore
) {
    private val keys = object {
        val owner = stringPreferencesKey("github_trace_owner")
        val repo = stringPreferencesKey("github_trace_repo")
        val branch = stringPreferencesKey("github_trace_branch")
        val prefix = stringPreferencesKey("github_trace_prefix")
    }

    val settings: Flow<GitHubTraceSettings> = dataStore.data.map { prefs ->
        GitHubTraceSettings(
            owner = prefs[keys.owner].orEmpty().trim(),
            repo = prefs[keys.repo].orEmpty().trim(),
            branch = prefs[keys.branch].orEmpty().trim(),
            pathPrefix = prefs[keys.prefix].orEmpty().ifBlank { "traces" }
        )
    }

    suspend fun current(): GitHubTraceSettings = settings.first()

    suspend fun save(value: GitHubTraceSettings) {
        dataStore.edit {
            it[keys.owner] = value.owner.trim()
            it[keys.repo] = value.repo.trim()
            it[keys.branch] = value.branch.trim()
            it[keys.prefix] = value.pathPrefix.trim().ifBlank { "traces" }
        }
    }

    fun pat(): String? = apiKeyStore.get(TOKEN_ALIAS)?.takeIf { it.isNotBlank() }

    fun savePat(token: String) {
        apiKeyStore.put(TOKEN_ALIAS, token.trim())
    }

    fun clearPat() {
        apiKeyStore.remove(TOKEN_ALIAS)
    }

    private companion object {
        const val TOKEN_ALIAS = "github_trace_token"
    }
}
