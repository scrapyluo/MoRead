package com.mozhi.reader.core.cloud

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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * 云端仓库（收藏对话，以及未来的云端书籍）的独立 GitHub 私有仓库配置。
 * 与「API 追踪」的 GitHub 配置互不影响；Token 存在加密存储里。
 */
data class CloudRepoSettings(
    val owner: String = "",
    val repo: String = "",
    val branch: String = "",
    /** 仓库数据根目录；收藏写 <root>/favorites/，未来书籍写 <root>/books/。 */
    val rootDir: String = DEFAULT_ROOT,
    val hasToken: Boolean = false
) {
    val configured: Boolean get() = owner.isNotBlank() && repo.isNotBlank()
    val effectiveBranch: String get() = branch.ifBlank { "main" }
    val effectiveRoot: String get() = rootDir.trim().trim('/').ifBlank { DEFAULT_ROOT }

    val favoritesRoot: String get() = "${effectiveRoot}/favorites"
    val booksRoot: String get() = "${effectiveRoot}/books"

    fun favoritesBookDir(bookKey: String): String = "$favoritesRoot/books/${seg(bookKey)}"
    fun favoritesLibraryDir(): String = "$favoritesRoot/library"
    fun favoriteDir(bookKey: String?, favoriteId: String): String =
        if (bookKey.isNullOrBlank()) "${favoritesLibraryDir()}/${seg(favoriteId)}"
        else "${favoritesBookDir(bookKey)}/${seg(favoriteId)}"

    private fun seg(value: String): String = value.trim().trim('/')

    companion object {
        const val DEFAULT_ROOT = "moread"
    }
}

@Singleton
class CloudRepoSettingsStore @Inject constructor(
    @ApplicationContext context: Context,
    private val dataStore: DataStore<Preferences>,
    private val apiKeyStore: ApiKeyStore
) {
    private val keys = object {
        val owner = stringPreferencesKey("cloud_repo_owner")
        val repo = stringPreferencesKey("cloud_repo_repo")
        val branch = stringPreferencesKey("cloud_repo_branch")
        val root = stringPreferencesKey("cloud_repo_root")
    }

    val settings: Flow<CloudRepoSettings> = dataStore.data.map { prefs -> read(prefs) }

    suspend fun current(): CloudRepoSettings = settings.first()

    suspend fun save(value: CloudRepoSettings) {
        dataStore.edit {
            it[keys.owner] = value.owner.trim()
            it[keys.repo] = value.repo.trim()
            it[keys.branch] = value.branch.trim()
            it[keys.root] = value.rootDir.trim().trim('/').ifBlank { CloudRepoSettings.DEFAULT_ROOT }
        }
    }

    fun pat(): String? = apiKeyStore.get(TOKEN_ALIAS)?.takeIf { it.isNotBlank() }

    fun savePat(token: String) = apiKeyStore.put(TOKEN_ALIAS, token.trim())

    fun clearPat() = apiKeyStore.remove(TOKEN_ALIAS)

    private fun read(prefs: Preferences) = CloudRepoSettings(
        owner = prefs[keys.owner].orEmpty().trim(),
        repo = prefs[keys.repo].orEmpty().trim(),
        branch = prefs[keys.branch].orEmpty().trim(),
        rootDir = prefs[keys.root].orEmpty().ifBlank { CloudRepoSettings.DEFAULT_ROOT },
        hasToken = pat() != null
    )

    private companion object {
        const val TOKEN_ALIAS = "cloud_repo_token"
    }
}
