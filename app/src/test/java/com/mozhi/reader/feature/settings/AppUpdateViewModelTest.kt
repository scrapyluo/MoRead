package com.mozhi.reader.feature.settings

import com.mozhi.reader.core.update.AppUpdateRepository
import com.mozhi.reader.core.update.AppUpdateState
import com.mozhi.reader.core.update.ReleaseHistoryState
import com.mozhi.reader.core.update.UpdatePreferencesStore
import com.mozhi.reader.core.update.UpdateRelease
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * 更新下载交给应用级作用域 + 前台服务后，界面侧的职责只剩两件：
 * 还没下载时触发后台下载并在完成时把文件交给安装器；失败时把错误显示出来。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateViewModelTest {
    private val repository = mockk<AppUpdateRepository>()
    private val preferences = mockk<UpdatePreferencesStore>()
    private val state = MutableStateFlow(AppUpdateState())
    private val historyState = MutableStateFlow(ReleaseHistoryState())
    private val release = UpdateRelease(
        tag = "v1.6.0-qa.3",
        title = "QA 1.6.0-qa.3",
        notes = "",
        assetUrl = "https://example.com/app.apk",
        assetName = "app.apk",
        assetBytes = 10,
        publishedAt = ""
    )

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { repository.state } returns state
        every { repository.history } returns historyState
        every { preferences.autoCheck } returns flowOf(false)
        every { repository.startDownload(any()) } just runs
    }

    @After fun teardown() = Dispatchers.resetMain()

    @Test
    fun startsBackgroundDownloadAndInstallsWhenItCompletes() = runTest(UnconfinedTestDispatcher()) {
        state.value = AppUpdateState(available = release)
        val model = AppUpdateViewModel(repository, preferences, mockk(relaxed = true))
        backgroundScope.launch { model.uiState.collect {} }
        val apk = File.createTempFile("update", ".apk").apply { deleteOnExit() }

        model.downloadOrInstall()
        verify(exactly = 1) { repository.startDownload(release) }

        state.value = state.value.copy(downloading = true, downloadProgress = 0.5f)
        state.value = state.value.copy(downloading = false, downloadProgress = 1f, downloadedApk = apk)
        assertEquals(AppUpdateEvent.Install(apk), model.events.first())
    }

    @Test
    fun installsAnAlreadyDownloadedApkWithoutDownloadingAgain() = runTest(UnconfinedTestDispatcher()) {
        val apk = File.createTempFile("update", ".apk").apply { deleteOnExit() }
        state.value = AppUpdateState(available = release, downloadedApk = apk)
        val model = AppUpdateViewModel(repository, preferences, mockk(relaxed = true))
        backgroundScope.launch { model.uiState.collect {} }

        model.downloadOrInstall()
        assertEquals(AppUpdateEvent.Install(apk), model.events.first())
        verify(exactly = 0) { repository.startDownload(any()) }
    }

    @Test
    fun loadsHistoryOnDemand() = runTest(UnconfinedTestDispatcher()) {
        coEvery { repository.loadHistory(any()) } just runs
        val model = AppUpdateViewModel(repository, preferences, mockk(relaxed = true))

        model.loadHistory()

        coVerify(exactly = 1) { repository.loadHistory(force = true) }
    }

    @Test
    fun reportsDownloadFailure() = runTest(UnconfinedTestDispatcher()) {
        state.value = AppUpdateState(available = release)
        val model = AppUpdateViewModel(repository, preferences, mockk(relaxed = true))
        backgroundScope.launch { model.uiState.collect {} }

        model.downloadOrInstall()
        state.value = state.value.copy(downloading = true)
        state.value = state.value.copy(downloading = false, error = "下载服务器返回 500")
        assertEquals(AppUpdateEvent.Message("下载服务器返回 500"), model.events.first())
    }
}
