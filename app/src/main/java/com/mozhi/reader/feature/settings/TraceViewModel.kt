package com.mozhi.reader.feature.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.mozhi.reader.core.database.dao.ChatDao
import com.mozhi.reader.core.diag.trace.GitHubTraceClient
import com.mozhi.reader.core.diag.trace.GitHubTraceSettings
import com.mozhi.reader.core.diag.trace.GitHubTraceSettingsStore
import com.mozhi.reader.core.diag.trace.SessionTraceStore
import com.mozhi.reader.core.diag.trace.TraceBundleBuilder
import com.mozhi.reader.core.diag.trace.TracePassphraseStore
import com.mozhi.reader.core.diag.trace.TracePolicy
import com.mozhi.reader.core.diag.trace.TraceCrypto
import com.mozhi.reader.core.diag.trace.TraceSummary
import com.mozhi.reader.core.diag.trace.TraceUploadScheduler
import com.mozhi.reader.core.diag.trace.TraceUploadWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TraceItem(val summary: TraceSummary, val title: String)

data class TraceUiState(
    val enabled: Boolean = false,
    val traces: List<TraceItem> = emptyList(),
    val settings: GitHubTraceSettings = GitHubTraceSettings(),
    val hasToken: Boolean = false,
    val hasDefaultPassphrase: Boolean = false,
    val working: Boolean = false,
    val loading: Boolean = true,
    val status: String? = null,
    val error: String? = null,
    val result: String? = null
)

@HiltViewModel
class TraceViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: SessionTraceStore,
    private val chatDao: ChatDao,
    private val settingsStore: GitHubTraceSettingsStore,
    private val gitHub: GitHubTraceClient,
    private val bundleBuilder: TraceBundleBuilder,
    private val passphraseStore: TracePassphraseStore
) : ViewModel() {
    private val _state = MutableStateFlow(
        TraceUiState(
            hasToken = settingsStore.pat() != null,
            hasDefaultPassphrase = passphraseStore.defaultPassphrase() != null
        )
    )
    val state: StateFlow<TraceUiState> = _state.asStateFlow()
    private val workManager = WorkManager.getInstance(context)
    private var uploadJob: Job? = null
    private var observeJob: Job? = null

    init {
        viewModelScope.launch {
            store.enabled.collect { enabled -> _state.update { it.copy(enabled = enabled) } }
        }
        viewModelScope.launch {
            settingsStore.settings.collect { settings -> _state.update { it.copy(settings = settings) } }
        }
        viewModelScope.launch {
            store.revision.collectLatest { reload() }
        }
        viewModelScope.launch {
            runCatching { store.prune() }
            reload()
        }
    }

    private suspend fun reload() {
        _state.update { it.copy(loading = true) }
        val items = withContext(Dispatchers.IO) {
            store.listSummaries().mapNotNull { summary ->
                val conversation = runCatching { chatDao.getConversation(summary.conversationId) }.getOrNull()
                if (!TracePolicy.isCompanionType(conversation?.type)) {
                    null
                } else {
                    TraceItem(summary, conversation?.title ?: "会话 #${summary.conversationId}")
                }
            }
        }
        _state.update { it.copy(traces = items, loading = false) }
    }

    fun refresh() {
        viewModelScope.launch { reload() }
    }

    fun setEnabled(value: Boolean) {
        viewModelScope.launch { store.setEnabled(value) }
    }

    fun delete(item: TraceItem) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.deleteTrace(item.summary.conversationId, item.summary.traceId) }
            reload()
        }
    }

    fun saveGitHub(settings: GitHubTraceSettings, token: String) {
        viewModelScope.launch {
            settingsStore.save(settings)
            if (token.isNotBlank()) settingsStore.savePat(token)
            _state.update {
                it.copy(
                    settings = settings,
                    hasToken = settingsStore.pat() != null,
                    result = "GitHub 设置已保存",
                    error = null
                )
            }
        }
    }

    fun clearGitHubToken() {
        settingsStore.clearPat()
        _state.update { it.copy(hasToken = false, result = "GitHub Token 已清除", error = null) }
    }

    fun testGitHub() {
        viewModelScope.launch {
            _state.update { it.copy(working = true, status = "正在测试 GitHub 连接", error = null, result = null) }
            runCatching { gitHub.testConnection() }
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
                    _state.update { it.copy(working = false, status = null, error = error.message ?: "连接失败") }
                }
        }
    }

    fun saveAndTestGitHub(settings: GitHubTraceSettings, token: String) {
        viewModelScope.launch {
            settingsStore.save(settings)
            if (token.isNotBlank()) settingsStore.savePat(token)
            _state.update {
                it.copy(
                    settings = settings,
                    hasToken = settingsStore.pat() != null,
                    working = true,
                    status = "正在测试 GitHub 连接",
                    error = null,
                    result = null
                )
            }
            runCatching { gitHub.testConnection() }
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
                    _state.update { it.copy(working = false, status = null, error = error.message ?: "连接失败") }
                }
        }
    }

    fun upload(item: TraceItem, passphrase: String?) {
        val effective = resolvePassphrase(passphrase) ?: return
        val settings = _state.value.settings
        if (!settings.configured || settingsStore.pat().isNullOrBlank()) {
            _state.update { it.copy(error = "请先配置私有 GitHub 仓库和 Token") }
            return
        }
        uploadJob?.cancel()
        uploadJob = viewModelScope.launch {
            _state.update { it.copy(working = true, status = "正在打包并加密", error = null, result = null) }
            runCatching {
                val encrypted = withContext(Dispatchers.IO) { buildEncrypted(item, effective) }
                TraceUploadScheduler.enqueue(context, encrypted, item.summary.traceId, item.summary.conversationId)
            }.onSuccess {
                _state.update { it.copy(status = "已加入上传队列", working = false) }
                observeUpload(item.summary.traceId)
            }.onFailure { error ->
                _state.update { it.copy(working = false, status = null, error = error.message ?: "打包失败") }
            }
        }
    }

    private fun observeUpload(traceId: String) {
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            workManager.getWorkInfosForUniqueWorkFlow("trace-upload-$traceId").collect { infos ->
                val info = infos.firstOrNull() ?: return@collect
                when (info.state) {
                    WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING -> {
                        _state.update { it.copy(working = true, status = "正在上传到 GitHub", error = null) }
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        val path = info.outputData.getString(TraceUploadWorker.KEY_PATH)
                        _state.update {
                            it.copy(
                                working = false,
                                status = null,
                                result = "上传成功：${path ?: traceId}",
                                error = null
                            )
                        }
                        reload()
                    }
                    WorkInfo.State.FAILED -> {
                        _state.update {
                            it.copy(
                                working = false,
                                status = null,
                                error = info.outputData.getString(TraceUploadWorker.KEY_ERROR) ?: "上传失败"
                            )
                        }
                    }
                    WorkInfo.State.CANCELLED -> {
                        _state.update { it.copy(working = false, status = null) }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun exportEncrypted(item: TraceItem, passphrase: String?, uri: Uri) {
        val effective = resolvePassphrase(passphrase) ?: return
        viewModelScope.launch {
            _state.update { it.copy(working = true, status = "正在生成加密包", error = null, result = null) }
            runCatching {
                val encrypted = withContext(Dispatchers.IO) { buildEncrypted(item, effective) }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        encrypted.inputStream().use { input -> input.copyTo(out) }
                    } ?: error("无法写入所选位置")
                }
                encrypted.delete()
            }.onSuccess {
                _state.update { it.copy(working = false, status = null, result = "加密包已保存") }
            }.onFailure { error ->
                _state.update { it.copy(working = false, status = null, error = error.message ?: "保存失败") }
            }
        }
    }

    fun saveDefaultPassphrase(value: String) {
        if (value.length < MIN_PASSPHRASE) {
            _state.update { it.copy(error = "默认口令至少 $MIN_PASSPHRASE 位") }
            return
        }
        passphraseStore.saveDefault(value)
        _state.update {
            it.copy(hasDefaultPassphrase = true, result = "默认加密口令已保存", error = null)
        }
    }

    fun clearDefaultPassphrase() {
        passphraseStore.clearDefault()
        _state.update {
            it.copy(hasDefaultPassphrase = false, result = "默认加密口令已清除", error = null)
        }
    }

    private fun resolvePassphrase(override: String?): String? {
        val custom = override?.takeIf { it.isNotBlank() }
        if (custom != null) {
            if (custom.length < MIN_PASSPHRASE) {
                _state.update { it.copy(error = "口令至少 $MIN_PASSPHRASE 位") }
                return null
            }
            return custom
        }
        return passphraseStore.defaultPassphrase() ?: run {
            _state.update { it.copy(error = "请先在会话追踪页设置默认加密口令") }
            null
        }
    }

    private suspend fun buildEncrypted(item: TraceItem, passphrase: String): File {
        val zip = bundleBuilder.build(item.summary)
        val dir = File(context.filesDir, "trace-upload").apply { mkdirs() }
        val encrypted = File(dir, "${item.summary.traceId}.enc")
        return try {
            TraceCrypto.encryptFile(zip, encrypted, passphrase.toCharArray())
            encrypted
        } finally {
            zip.delete()
        }
    }

    fun clearMessage() {
        _state.update { it.copy(status = null, error = null, result = null) }
    }

    private companion object {
        const val MIN_PASSPHRASE = 8
    }
}
