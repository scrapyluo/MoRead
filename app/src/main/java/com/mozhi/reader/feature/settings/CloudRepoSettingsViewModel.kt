package com.mozhi.reader.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mozhi.reader.core.cloud.CloudRepoSettings
import com.mozhi.reader.core.cloud.CloudRepoSettingsStore
import com.mozhi.reader.core.cloud.GitHubRepoClient
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CloudRepoSettingsUiState(
    val settings: CloudRepoSettings = CloudRepoSettings(),
    val working: Boolean = false,
    val status: String? = null,
    val result: String? = null,
    val error: String? = null
)

@HiltViewModel
class CloudRepoSettingsViewModel @Inject constructor(
    private val settingsStore: CloudRepoSettingsStore,
    private val client: GitHubRepoClient
) : ViewModel() {
    private val _state = MutableStateFlow(CloudRepoSettingsUiState())
    val state: StateFlow<CloudRepoSettingsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val settings = settingsStore.current()
            _state.update { it.copy(settings = settings) }
        }
    }

    fun save(owner: String, repo: String, branch: String, rootDir: String, token: String) {
        viewModelScope.launch {
            val settings = CloudRepoSettings(owner = owner, repo = repo, branch = branch, rootDir = rootDir)
            settingsStore.save(settings)
            if (token.isNotBlank()) settingsStore.savePat(token)
            _state.update {
                it.copy(
                    settings = settings.copy(hasToken = settingsStore.pat() != null),
                    result = "云端仓库设置已保存",
                    error = null
                )
            }
        }
    }

    fun saveAndTest(owner: String, repo: String, branch: String, rootDir: String, token: String) {
        viewModelScope.launch {
            val settings = CloudRepoSettings(owner = owner, repo = repo, branch = branch, rootDir = rootDir)
            settingsStore.save(settings)
            if (token.isNotBlank()) settingsStore.savePat(token)
            _state.update {
                it.copy(
                    settings = settings.copy(hasToken = settingsStore.pat() != null),
                    working = true,
                    status = "正在测试 GitHub 连接",
                    result = null,
                    error = null
                )
            }
            runCatching { client.testConnection(settings) }
                .onSuccess { check ->
                    _state.update {
                        it.copy(
                            working = false,
                            status = null,
                            result = "连接成功：私有仓库，分支 ${check.branch}"
                        )
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            working = false,
                            status = null,
                            error = error.message ?: "连接失败"
                        )
                    }
                }
        }
    }

    fun clearToken() {
        settingsStore.clearPat()
        _state.update {
            it.copy(
                settings = it.settings.copy(hasToken = false),
                result = "GitHub Token 已清除",
                error = null
            )
        }
    }
}
