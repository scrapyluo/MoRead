package com.mozhi.reader.core.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import com.mozhi.reader.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

data class UpdateRelease(
    val tag: String,
    val title: String,
    val notes: String,
    val assetUrl: String,
    val assetName: String,
    val assetBytes: Long,
    val publishedAt: String
)

/** 更新历史里的一版：只要求 feed 里有 tag，不要求带 APK 附件（旧版本/无附件条目同样展示）。 */
@Serializable
data class ReleaseHistoryEntry(
    val tag: String,
    val title: String,
    val notes: String,
    val publishedAt: String
)

data class ReleaseHistoryState(
    val loading: Boolean = false,
    /** null 表示还没有任何可用数据（加载中或失败）；空列表表示确实没有记录。 */
    val entries: List<ReleaseHistoryEntry>? = null,
    val error: String? = null
)

data class AppUpdateState(
    val checking: Boolean = false,
    val available: UpdateRelease? = null,
    val upToDate: Boolean = false,
    val downloading: Boolean = false,
    val downloadProgress: Float? = null,
    val downloadedApk: File? = null,
    val error: String? = null
)

@Singleton
class AppUpdateRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val httpClient: OkHttpClient
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(AppUpdateState())
    val state = mutableState.asStateFlow()

    private val mutableHistory = MutableStateFlow(ReleaseHistoryState())
    val history = mutableHistory.asStateFlow()

    /** 本进程内是否已成功检查过一次：每次冷启动自动检查一次，同一进程内不重复请求。 */
    private var checkedInProcess = false

    /** 本进程内是否已成功加载过历史：进入更新历史页时 force 刷新，不必重复请求。 */
    private var historyLoadedInProcess = false

    /** 下载跑在应用级作用域里：不随设置页退栈或某个 ViewModel 清除而取消，切后台时由前台服务保活。 */
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun check(force: Boolean = false) = mutex.withLock {
        if (!force && checkedInProcess) return@withLock
        mutableState.value = mutableState.value.copy(checking = true, error = null, upToDate = false)
        try {
            val releases = withContext(Dispatchers.IO) { fetchReleases() }
            // 检查更新与更新历史读同一个 feed：成功一次就顺手刷新历史与缓存，历史页无需再请求。
            publishHistory(releases.toHistoryEntries())
            val latest = releases
                .filterNot { it.draft }
                .mapNotNull { it.toUpdateRelease() }
                .maxWithOrNull { a, b -> compareVersionNames(a.tag, b.tag) }
            val available = latest?.takeIf { compareVersionNames(it.tag, BuildConfig.VERSION_NAME) > 0 }
            // 上次下载在进程存活期间已完成或缓存里还留着校验通过的安装包：直接显示「安装」。
            val cached = available?.let { withContext(Dispatchers.IO) { cachedApk(it) } }
            mutableState.value = mutableState.value.copy(
                checking = false,
                available = available,
                upToDate = available == null,
                downloadedApk = cached,
                error = null
            )
            checkedInProcess = true
        } catch (error: Throwable) {
            mutableState.value = mutableState.value.copy(
                checking = false,
                error = error.message ?: "检查更新失败"
            )
        }
    }

    /**
     * 加载更新历史（feed 里全部非 draft 版本，按版本号倒序）。
     * 成功时写本地缓存；请求失败时回退到上次缓存，只有既无缓存又请求失败才把 error 留给界面。
     */
    suspend fun loadHistory(force: Boolean = false) = mutex.withLock {
        if (!force && historyLoadedInProcess) return@withLock
        mutableHistory.value = mutableHistory.value.copy(loading = true, error = null)
        try {
            val releases = withContext(Dispatchers.IO) { fetchReleases() }
            publishHistory(releases.toHistoryEntries())
        } catch (error: Throwable) {
            val cached = withContext(Dispatchers.IO) { readHistoryCache() }
            mutableHistory.value = ReleaseHistoryState(
                loading = false,
                entries = cached ?: mutableHistory.value.entries,
                error = error.message ?: "加载更新历史失败"
            )
        }
    }

    private suspend fun publishHistory(entries: List<ReleaseHistoryEntry>) {
        withContext(Dispatchers.IO) { saveHistoryCache(entries) }
        mutableHistory.value = ReleaseHistoryState(loading = false, entries = entries, error = null)
        historyLoadedInProcess = true
    }

    private fun historyCacheFile(): File = File(File(context.filesDir, UPDATE_HISTORY_DIRECTORY), UPDATE_HISTORY_FILE)

    private fun saveHistoryCache(entries: List<ReleaseHistoryEntry>) {
        runCatching {
            val file = historyCacheFile()
            file.parentFile?.mkdirs()
            file.writeText(UPDATE_JSON.encodeToString(ListSerializer(ReleaseHistoryEntry.serializer()), entries))
        }
    }

    private fun readHistoryCache(): List<ReleaseHistoryEntry>? = runCatching {
        val file = historyCacheFile()
        if (!file.isFile) return null
        UPDATE_JSON.decodeFromString(ListSerializer(ReleaseHistoryEntry.serializer()), file.readText())
    }.getOrNull()

    /**
     * 应用级下载入口：状态先同步置为下载中，工作提交到应用级作用域。
     * 由界面触发、[AppUpdateDownloadService] 保活；下载本身不绑定任何界面生命周期。
     */
    fun startDownload(release: UpdateRelease) {
        if (mutableState.value.downloading) return
        val output = outputFile(release)
        mutableState.value = mutableState.value.copy(
            downloading = true,
            downloadProgress = 0f,
            downloadedApk = mutableState.value.downloadedApk?.takeIf { it.isFile && it.absolutePath == output.absolutePath },
            error = null
        )
        downloadScope.launch { runCatching { download(release) } }
    }

    suspend fun download(release: UpdateRelease): File = mutex.withLock {
        val output = outputFile(release)
        val existing = mutableState.value.downloadedApk?.takeIf { it.isFile && it.absolutePath == output.absolutePath }
            ?: cachedApk(release)
        if (existing != null) {
            mutableState.value = mutableState.value.copy(
                downloading = false,
                downloadProgress = 1f,
                downloadedApk = existing,
                error = null
            )
            return@withLock existing
        }
        mutableState.value = mutableState.value.copy(
            downloading = true,
            downloadProgress = 0f,
            error = null
        )
        try {
            val file = withContext(Dispatchers.IO) { downloadApk(release, output) }
            mutableState.value = mutableState.value.copy(
                downloading = false,
                downloadProgress = 1f,
                downloadedApk = file
            )
            file
        } catch (error: Throwable) {
            File(output.parentFile, "${output.name}.part").delete()
            mutableState.value = mutableState.value.copy(
                downloading = false,
                downloadProgress = null,
                error = error.message ?: "下载更新失败"
            )
            throw error
        }
    }

    fun clearError() {
        mutableState.value = mutableState.value.copy(error = null)
    }

    private fun outputFile(release: UpdateRelease): File =
        File(File(context.cacheDir, UPDATE_DOWNLOAD_DIRECTORY), "${release.tag.sanitizeFileName()}.apk")

    /** 缓存里已有同版本、校验通过（包名/版本号/签名）的安装包时直接复用，避免重复下载 58MB。 */
    private fun cachedApk(release: UpdateRelease): File? =
        outputFile(release).takeIf { it.isFile && runCatching { verifyDownloadedApk(it) }.isSuccess }

    private fun fetchReleases(): List<GitHubRelease> {
        val urls = updateFeedUrls(
            BuildConfig.UPDATE_RELEASES_API,
            BuildConfig.UPDATE_RELEASES_API_FALLBACKS
        )
        val errors = mutableListOf<String>()
        urls.forEach { url ->
            try {
                return fetchReleasesFrom(url)
            } catch (error: Throwable) {
                errors += error.message ?: "请求失败"
            }
        }
        error(errors.distinct().joinToString("；").ifBlank { "未配置更新源" })
    }

    private fun fetchReleasesFrom(url: String): List<GitHubRelease> {
        val request = Request.Builder()
            // 正式包查官方仓库；可并存安装的 QA 包查自己的更新源（见 app/build.gradle.kts）。
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "MoRead/${BuildConfig.VERSION_NAME}")
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val source = if (url.contains("gitee.com", ignoreCase = true)) "Gitee" else "GitHub"
                error("$source 返回 ${response.code}")
            }
            return UPDATE_JSON.decodeFromString(
                ListSerializer(GitHubRelease.serializer()),
                response.body.string()
            )
        }
    }

    private fun downloadApk(release: UpdateRelease, output: File): File {
        output.parentFile?.mkdirs()
        val partial = File(output.parentFile, "${output.name}.part")
        val request = Request.Builder()
            .url(release.assetUrl)
            .header("User-Agent", "MoRead/${BuildConfig.VERSION_NAME}")
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("下载服务器返回 ${response.code}")
            val body = response.body
            val total = body.contentLength().takeIf { it > 0 }
                ?: release.assetBytes.takeIf { it > 0 }
            if (total == null) mutableState.value = mutableState.value.copy(downloadProgress = null)
            partial.outputStream().buffered().use { sink ->
                body.byteStream().use { source ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    var copied = 0L
                    var reportedAt = 0L
                    var reportedProgress = -1f
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                        copied += read
                        val progress = total?.let { (copied.toFloat() / it).coerceIn(0f, 1f) } ?: continue
                        val now = System.nanoTime() / 1_000_000
                        if (shouldReportProgress(reportedProgress, progress, now - reportedAt)) {
                            reportedAt = now
                            reportedProgress = progress
                            mutableState.value = mutableState.value.copy(downloadProgress = progress)
                        }
                    }
                }
            }
        }
        verifyDownloadedApk(partial)
        if (output.exists()) output.delete()
        check(partial.renameTo(output)) { "无法保存更新文件" }
        return output
    }

    private fun verifyDownloadedApk(file: File) {
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        }
        val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: error("下载的文件不是有效 APK")
        check(archive.packageName == context.packageName) { "更新包的应用标识不匹配" }
        check(PackageInfoCompat.getLongVersionCode(archive) > BuildConfig.VERSION_CODE.toLong()) {
            "更新包版本号不高于当前版本"
        }
        val installed = context.packageManager.getPackageInfo(context.packageName, flags)
        check(archive.signerDigests() == installed.signerDigests()) {
            "更新包签名与当前应用不一致，已阻止安装"
        }
    }

    private fun PackageInfo.signerDigests(): Set<String> {
        val certificateSignatures = if (Build.VERSION.SDK_INT >= 28) {
            signingInfo?.let { info ->
                if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
            }.orEmpty()
        } else {
            @Suppress("DEPRECATION") signatures.orEmpty()
        }
        return certificateSignatures.mapTo(linkedSetOf()) { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }

    @Serializable
    internal data class GitHubRelease(
        @SerialName("tag_name") val tagName: String = "",
        val name: String? = null,
        val body: String? = null,
        val draft: Boolean = false,
        @SerialName("published_at") val publishedAt: String? = null,
        val assets: List<GitHubAsset> = emptyList()
    ) {
        fun toUpdateRelease(): UpdateRelease? {
            val asset = assets.firstOrNull {
                it.name.endsWith(".apk", ignoreCase = true) &&
                    it.name.contains("mozhi", ignoreCase = true)
            } ?: assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) } ?: return null
            if (tagName.isBlank() || asset.url.isBlank()) return null
            return UpdateRelease(
                tag = tagName,
                title = name?.takeIf(String::isNotBlank) ?: tagName,
                notes = body.orEmpty(),
                assetUrl = asset.url,
                assetName = asset.name,
                assetBytes = asset.size,
                publishedAt = publishedAt.orEmpty()
            )
        }

        /** 历史条目不要求带 APK 附件：只要不是草稿且有 tag 就展示。 */
        fun toHistoryEntry(): ReleaseHistoryEntry? {
            if (tagName.isBlank()) return null
            return ReleaseHistoryEntry(
                tag = tagName,
                title = name?.takeIf(String::isNotBlank) ?: tagName,
                notes = body.orEmpty(),
                publishedAt = publishedAt.orEmpty()
            )
        }
    }

    @Serializable
    internal data class GitHubAsset(
        val name: String = "",
        @SerialName("browser_download_url") val url: String = "",
        val size: Long = 0
    )

    private companion object {
        const val DOWNLOAD_BUFFER_BYTES = 512 * 1024
        const val UPDATE_HISTORY_DIRECTORY = "update"
        const val UPDATE_HISTORY_FILE = "release-history.json"
    }
}

private val UPDATE_JSON = Json { ignoreUnknownKeys = true }

/** 更新源候选顺序：主源在前，备用源按逗号分隔并去重。 */
internal fun updateFeedUrls(primary: String, fallbacks: String): List<String> =
    (listOf(primary) + fallbacks.split(','))
        .map(String::trim)
        .filter(String::isNotBlank)
        .distinct()

private fun List<AppUpdateRepository.GitHubRelease>.toHistoryEntries(): List<ReleaseHistoryEntry> =
    filterNot { it.draft }
        .mapNotNull { it.toHistoryEntry() }
        .sortedWith { a, b -> compareVersionNames(b.tag, a.tag) }

/** 把更新源（GitHub releases API / Gitee releases.json 结构）解析成更新历史：忽略草稿，按版本号倒序。 */
internal fun parseReleaseHistory(json: String): List<ReleaseHistoryEntry> =
    UPDATE_JSON.decodeFromString(
        ListSerializer(AppUpdateRepository.GitHubRelease.serializer()),
        json
    )
        .toHistoryEntries()

/**
 * 下载进度回报节流：进度每前进 1% 且距上次至少 250ms，或距上次已满 1s 才回报一次。
 * 网络分片可能远小于 1%（慢网）或连续到达（快网）；逐片刷新会让通知栏与界面每秒被刷新几百次。
 */
internal fun shouldReportProgress(lastReported: Float, progress: Float, elapsedMs: Long): Boolean {
    if (lastReported < 0f) return true
    if (elapsedMs >= PROGRESS_MAX_INTERVAL_MS) return true
    return elapsedMs >= PROGRESS_MIN_INTERVAL_MS && progress - lastReported >= PROGRESS_STEP
}

private const val PROGRESS_STEP = 0.01f
private const val PROGRESS_MIN_INTERVAL_MS = 250L
private const val PROGRESS_MAX_INTERVAL_MS = 1_000L

/** 足够覆盖项目版本号（v0.10.0-beta4 / 1.2.0-rc.1）的 SemVer 比较。 */
internal fun compareVersionNames(left: String, right: String): Int {
    fun parse(value: String): Pair<List<Int>, List<String>?> {
        val clean = value.trim().removePrefix("v").removePrefix("V")
        val main = clean.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val pre = clean.substringAfter('-', "").takeIf(String::isNotBlank)?.split('.', '-')
        return main to pre
    }
    val (leftMain, leftPre) = parse(left)
    val (rightMain, rightPre) = parse(right)
    repeat(maxOf(leftMain.size, rightMain.size)) { index ->
        val compared = leftMain.getOrElse(index) { 0 }.compareTo(rightMain.getOrElse(index) { 0 })
        if (compared != 0) return compared
    }
    if (leftPre == null && rightPre != null) return 1
    if (leftPre != null && rightPre == null) return -1
    if (leftPre == null) return 0
    repeat(maxOf(leftPre.size, rightPre!!.size)) { index ->
        val a = leftPre.getOrNull(index) ?: return -1
        val b = rightPre.getOrNull(index) ?: return 1
        val aNumber = a.toIntOrNull()
        val bNumber = b.toIntOrNull()
        val compared = when {
            aNumber != null && bNumber != null -> aNumber.compareTo(bNumber)
            aNumber != null -> -1
            bNumber != null -> 1
            else -> a.compareTo(b, ignoreCase = true)
        }
        if (compared != 0) return compared
    }
    return 0
}

private fun String.sanitizeFileName(): String = replace(Regex("[^A-Za-z0-9._-]"), "_")
