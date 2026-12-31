package com.mozhi.reader.core.diag.trace

import com.mozhi.reader.core.diag.SkipApiCallLogging
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

class GitHubTraceException(message: String) : Exception(message)

data class GitHubRepoCheck(
    val defaultBranch: String,
    val branch: String,
    val private: Boolean
)

data class GitHubUploadResult(
    val path: String,
    val htmlUrl: String?,
    val commitSha: String?
)

/**
 * 只写专用私有仓库的单文件 Contents API 客户端。Token 只进 Authorization 头；
 * 请求带 SkipApiCallLogging，避免 GitHub PAT 或上传内容进入诊断/会话追踪。
 */
@Singleton
class GitHubTraceClient @Inject constructor(
    httpClient: OkHttpClient,
    private val settingsStore: GitHubTraceSettingsStore
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = httpClient.newBuilder()
        .callTimeout(180, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    suspend fun testConnection(): GitHubRepoCheck = withContext(Dispatchers.IO) {
        val settings = settingsStore.current()
        val token = requireToken()
        if (!settings.configured) throw GitHubTraceException("请先填写 GitHub owner 和 repo")
        val repo = getJson("/repos/${seg(settings.owner)}/${seg(settings.repo)}", token)
        val private = (repo["private"] as? JsonPrimitive)?.contentOrNull?.toBoolean() == true
        if (!private) throw GitHubTraceException("目标仓库不是私有仓库，已拒绝上传")
        val defaultBranch = (repo["default_branch"] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.isNotBlank() } ?: "main"
        val branch = settings.branch.ifBlank { defaultBranch }
        val branchResponse = request(
            Request.Builder()
                .url("$API/repos/${seg(settings.owner)}/${seg(settings.repo)}/branches/${seg(branch)}")
                .header("Authorization", "Bearer $token")
                .header("Accept", ACCEPT)
                .header("X-GitHub-Api-Version", API_VERSION)
                .header("User-Agent", USER_AGENT)
                .tag(SkipApiCallLogging::class.java, SkipApiCallLogging)
                .get()
                .build()
        )
        branchResponse.use { response ->
            if (!response.isSuccessful) {
                throw GitHubTraceException("分支 $branch 不存在或无权限访问")
            }
        }
        val permissions = repo["permissions"] as? JsonObject
        val canPush = (permissions?.get("push") as? JsonPrimitive)?.contentOrNull?.toBoolean()
        if (canPush == false) throw GitHubTraceException("当前 Token 没有该仓库的写权限")
        GitHubRepoCheck(defaultBranch = defaultBranch, branch = branch, private = true)
    }

    suspend fun upload(
        encryptedFile: File,
        traceId: String,
        onProgress: (String) -> Unit = {}
    ): GitHubUploadResult = withContext(Dispatchers.IO) {
        if (!encryptedFile.isFile) throw GitHubTraceException("加密文件不存在")
        val size = encryptedFile.length()
        if (size > MAX_UPLOAD_BYTES) {
            throw GitHubTraceException("加密包过大（${size / 1024 / 1024} MB），请改用本地加密导出")
        }
        val settings = settingsStore.current()
        val token = requireToken()
        if (!settings.configured) throw GitHubTraceException("请先填写 GitHub owner 和 repo")
        val check = testConnection()
        val branch = check.branch
        val prefix = settings.effectivePrefix
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
        val path = "$prefix/$date/$traceId.enc"
        onProgress("读取加密包")
        val content = Base64.getEncoder().encodeToString(encryptedFile.readBytes())

        onProgress("检查远端是否已存在")
        val existingSha = existingSha(settings, token, branch, path)
        val payload = buildJsonObject {
            put("message", "Add encrypted API trace $traceId")
            put("content", content)
            put("branch", branch)
            existingSha?.let { put("sha", it) }
        }
        onProgress("上传到 GitHub")
        val response = request(
            Request.Builder()
                .url("$API/repos/${seg(settings.owner)}/${seg(settings.repo)}/contents/${encodePath(path)}")
                .header("Authorization", "Bearer $token")
                .header("Accept", ACCEPT)
                .header("X-GitHub-Api-Version", API_VERSION)
                .header("User-Agent", USER_AGENT)
                .tag(SkipApiCallLogging::class.java, SkipApiCallLogging)
                .put(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        response.use { result ->
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) throw GitHubTraceException(githubError(result.code, body))
            val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            val htmlUrl = ((root?.get("content") as? JsonObject)?.get("html_url") as? JsonPrimitive)?.contentOrNull
            val commitSha = ((root?.get("commit") as? JsonObject)?.get("sha") as? JsonPrimitive)?.contentOrNull
            onProgress("上传完成")
            GitHubUploadResult(path = path, htmlUrl = htmlUrl, commitSha = commitSha)
        }
    }

    private fun existingSha(settings: GitHubTraceSettings, token: String, branch: String, path: String): String? {
        val response = request(
            Request.Builder()
                .url("$API/repos/${seg(settings.owner)}/${seg(settings.repo)}/contents/${encodePath(path)}?ref=${seg(branch)}")
                .header("Authorization", "Bearer $token")
                .header("Accept", ACCEPT)
                .header("X-GitHub-Api-Version", API_VERSION)
                .header("User-Agent", USER_AGENT)
                .tag(SkipApiCallLogging::class.java, SkipApiCallLogging)
                .get()
                .build()
        )
        response.use { result ->
            if (result.code == 404) return null
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) throw GitHubTraceException(githubError(result.code, body))
            val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            return (root?.get("sha") as? JsonPrimitive)?.contentOrNull
        }
    }

    private fun getJson(path: String, token: String): JsonObject {
        val response = request(
            Request.Builder()
                .url("$API$path")
                .header("Authorization", "Bearer $token")
                .header("Accept", ACCEPT)
                .header("X-GitHub-Api-Version", API_VERSION)
                .header("User-Agent", USER_AGENT)
                .tag(SkipApiCallLogging::class.java, SkipApiCallLogging)
                .get()
                .build()
        )
        response.use { result ->
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) throw GitHubTraceException(githubError(result.code, body))
            return runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                ?: throw GitHubTraceException("GitHub 返回了无法解析的响应")
        }
    }

    private fun request(request: Request): Response =
        runCatching { client.newCall(request).execute() }
            .getOrElse { throw GitHubTraceException("GitHub 请求失败：${it.message ?: it.javaClass.simpleName}") }

    private fun requireToken(): String =
        settingsStore.pat() ?: throw GitHubTraceException("请先保存 GitHub Token")

    private fun githubError(code: Int, body: String): String {
        val message = runCatching {
            val root = json.parseToJsonElement(body) as? JsonObject
            (root?.get("message") as? JsonPrimitive)?.contentOrNull
        }.getOrNull()
        return when {
            code == 401 -> "GitHub Token 无效或已过期"
            code == 403 -> "GitHub 拒绝访问：${message ?: "权限或限流"}"
            code == 404 -> "仓库或路径不存在：${message ?: "请检查 owner/repo/branch"}"
            code == 422 -> "GitHub 拒绝提交：${message ?: "参数无效"}"
            else -> "GitHub 返回 $code：${message ?: body.take(200)}"
        }
    }

    private fun seg(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private fun encodePath(path: String): String = path.split('/').joinToString("/") { seg(it) }

    private companion object {
        const val API = "https://api.github.com"
        const val ACCEPT = "application/vnd.github+json"
        const val API_VERSION = "2022-11-28"
        const val USER_AGENT = "MoRead"
        const val MAX_UPLOAD_BYTES = 40L * 1024 * 1024
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
