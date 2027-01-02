package com.mozhi.reader.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mozhi.reader.core.update.AppUpdateDownloadService
import com.mozhi.reader.core.update.AppUpdateRepository
import com.mozhi.reader.core.update.AppUpdateState
import com.mozhi.reader.core.update.ReleaseHistoryState
import com.mozhi.reader.core.update.UpdatePreferencesStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AppUpdateUiState(
    val update: AppUpdateState = AppUpdateState(),
    val autoCheck: Boolean = true
)

sealed interface AppUpdateEvent {
    data class Install(val file: File) : AppUpdateEvent
    data class Message(val text: String) : AppUpdateEvent
}

@HiltViewModel
class AppUpdateViewModel @Inject constructor(
    private val repository: AppUpdateRepository,
    private val preferences: UpdatePreferencesStore,
    @ApplicationContext private val context: Context
) : ViewModel() {
    val uiState = combine(repository.state, preferences.autoCheck) { update, auto ->
        AppUpdateUiState(update, auto)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppUpdateUiState())

    val history: StateFlow<ReleaseHistoryState> = repository.history

    private val eventChannel = Channel<AppUpdateEvent>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            if (preferences.autoCheck.first()) repository.check(force = false)
        }
    }

    fun setAutoCheck(enabled: Boolean) {
        viewModelScope.launch { preferences.setAutoCheck(enabled) }
    }

    fun checkNow() {
        viewModelScope.launch { repository.check(force = true) }
    }

    /** 更新历史页进入时刷新（请求失败会由仓库回退到本地缓存）。 */
    fun loadHistory() {
        viewModelScope.launch { repository.loadHistory(force = true) }
    }

    fun downloadOrInstall() {
        val update = uiState.value.update
        val release = update.available ?: return
        update.downloadedApk?.takeIf { it.isFile }?.let { file ->
            viewModelScope.launch { eventChannel.send(AppUpdateEvent.Install(file)) }
            return
        }
        // 下载交给应用级作用域 + 前台服务：切出应用、熄屏、离开设置页都不会中途掐断；
        // 本协程只负责界面还在时把结果交给安装器，界面已关闭则由完成通知兜底。
        repository.startDownload(release)
        runCatching { AppUpdateDownloadService.start(context) }
        viewModelScope.launch {
            val result = repository.state
                .filter { !it.downloading && (it.downloadedApk?.isFile == true || it.error != null) }
                .first()
            val file = result.downloadedApk?.takeIf { it.isFile }
            if (file != null && result.error == null) {
                eventChannel.send(AppUpdateEvent.Install(file))
            } else {
                eventChannel.send(AppUpdateEvent.Message(result.error ?: "下载更新失败"))
            }
        }
    }

    fun clearError() = repository.clearError()
}
