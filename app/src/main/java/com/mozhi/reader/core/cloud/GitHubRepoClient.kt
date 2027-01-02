package com.mozhi.reader.core.cloud

import com.mozhi.reader.core.diag.SkipApiCallLogging
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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

class GitHubRepoException(message: String) : Exception(message)

data class GitHubRepoCheck(
    val defaultBranch: String,
    val branch: String,
    val private: Boolean
)

data class RemoteEntry(
    val name: String,
    val path: String,
    val sha: String?,
    val size: Long,
    val type: String
) {
    val isDir: Boolean get() = type == "dir"
}

data class PutFileResult(
    val path: String,
    val sha: String?
)

/**
 * 通用 GitHub 私有仓库 Contents API 客户端：列目录、读文件、上传/更新、删除。
 * 不包含收藏专用逻辑，未来云端书籍可复用同一份配置与客户端。
 * Token 只进 Authorization 头；请求带 SkipApiCallLogging，内容和 Token 不进诊断日志。
 */
@Singleton
class GitHubRepoClient @Inject constructor(
    httpClient: OkHttpClient,
    private val settingsStore: CloudRepoSettingsStore
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = httpClient.newBuilder()
        .callTimeout(180, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    suspend fun testConnection(settings: CloudRepoSettings? = null): GitHubRepoCheck =
        withContext(Dispatchers.IO) {
            val s = settings ?: settingsStore.current()
            val token = requireToken()
            if (!s.configured) throw GitHubRepoException("请先填写 GitHub owner 和 repo")
            val repo = getJsonObject("/repos/${seg(s.owner)}/${seg(s.repo)}", token)
            val private = (repo["private"] as? JsonPrimitive)?.contentOrNull?.toBoolean() == true
            if (!private) throw GitHubRepoException("目标仓库不是私有仓库，已拒绝使用")
            val defaultBranch = (repo["default_branch"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: "main"
            val branch = s.effectiveBranch
            val branchResponse = request(
                Request.Builder()
                    .url("$API/repos/${seg(s.owner)}/${seg(s.repo)}/branches/${seg(branch)}")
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
                    throw GitHubRepoException("分支 $branch 不存在或无权限访问")
                }
            }
            val permissions = repo["permissions"] as? JsonObject
            val canPush = (permissions?.get("push") as? JsonPrimitive)?.contentOrNull?.toBoolean()
            if (canPush == false) throw GitHubRepoException("当前 Token 没有该仓库的写权限")
            GitHubRepoCheck(defaultBranch = defaultBranch, branch = branch, private = true)
        }

    /** 列出目录内容；目录不存在返回空列表。 */
    suspend fun listDirectory(path: String): List<RemoteEntry> = withContext(Dispatchers.IO) {
        val s = settingsStore.current()
        val token = requireToken()
        val url = "$API/repos/${seg(s.owner)}/${seg(s.repo)}/contents/${encodePath(path)}?ref=${seg(s.effectiveBranch)}"
        val response = request(
            Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Accept", ACCEPT)
                .header("X-GitHub-Api-Version", API_VERSION)
                .header("User-Agent", USER_AGENT)
                .tag(SkipApiCallLogging::class.java, SkipApiCallLogging)
                .get()
                .build()
        )
        response.use { result ->
            if (result.code == 404) return@withContext emptyList()
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) throw GitHubRepoException(githubError(result.code, body))
            val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
            val array = root as? JsonArray ?: return@withContext emptyList()
            array.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val name = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                RemoteEntry(
                    name = name,
                    path = (obj["path"] as? JsonPrimitive)?.contentOrNull ?: "$path/$name",
                    sha = (obj["sha"] as? JsonPrimitive)?.contentOrNull,
                    size = (obj["size"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L,
                    type = (obj["type"] as? JsonPrimitive)?.contentOrNull ?: "file"
                )
            }
        }
    }

    suspend fun getSha(path: String): String? = withContext(Dispatchers.IO) {
        val s = settingsStore.current()
        val token = requireToken()
        val response = request(
            Request.Builder()
                .url("$API/repos/${seg(s.owner)}/${seg(s.repo)}/contents/${encodePath(path)}?ref=${seg(s.effectiveBranch)}")
                .header("Authorization", "Bearer $token")
                .header("Accept", ACCEPT)
                .header("X-GitHub-Api-Version", API_VERSION)
                .header("User-Agent", USER_AGENT)
                .tag(SkipApiCallLogging::class.java, SkipApiCallLogging)
                .get()
                .build()
        )
        response.use { result ->
            if (result.code == 404) return@withContext null
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) throw GitHubRepoException(githubError(result.code, body))
            val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            (root?.get("sha") as? JsonPrimitive)?.contentOrNull
        }
    }

    /** 下载文件原始字节。 */
    suspend fun download(path: String): ByteArray = withContext(Dispatchers.IO) {
        val s = settingsStore.current()
        val token = requireToken()
        val response = request(
            Request.Builder()
                .url("$API/repos/${seg(s.owner)}/${seg(s.repo)}/contents/${encodePath(path)}?ref=${seg(s.effectiveBranch)}")
                .header("Authorization", "Bearer $token")
                .header("Accept", RAW_ACCEPT)
                .header("X-GitHub-Api-Version", API_VERSION)
                .header("User-Agent", USER_AGENT)
                .tag(SkipApiCallLogging::class.java, SkipApiCallLogging)
                .get()
                .build()
        )
        response.use { result ->
            if (!result.isSuccessful) {
                val body = runCatching { result.body?.string() }.getOrNull().orEmpty()
                throw GitHubRepoException(githubError(result.code, body))
            }
            result.body?.bytes() ?: ByteArray(0)
        }
    }

    /**
     * 上传或更新文件。未提供 [existingSha] 时会先查一次；文件不存在时自动新建。
     * 返回新的 blob sha，便于记录本地缓存版本。
     */
    suspend fun putFile(
        path: String,
        bytes: ByteArray,
        message: String,
        existingSha: String? = null,
        skipLookup: Boolean = false
    ): PutFileResult = withContext(Dispatchers.IO) {
        val s = settingsStore.current()
        val token = requireToken()
        val sha = existingSha ?: if (skipLookup) null else getSha(path)
        val payload = buildJsonObject {
            put("message", message)
            put("content", Base64.getEncoder().encodeToString(bytes))
            put("branch", s.effectiveBranch)
            sha?.let { put("sha", it) }
        }
        val response = request(
            Request.Builder()
                .url("$API/repos/${seg(s.owner)}/${seg(s.repo)}/contents/${encodePath(path)}")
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
            if (!result.isSuccessful) throw GitHubRepoException(githubError(result.code, body))
            val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            val newSha = ((root?.get("content") as? JsonObject)?.get("sha") as? JsonPrimitive)?.contentOrNull
            PutFileResult(path = path, sha = newSha)
        }
    }

    /** 删除文件；文件已不存在视为成功。 */
    suspend fun deleteFile(path: String, sha: String?, message: String) = withContext(Dispatchers.IO) {
        val s = settingsStore.current()
        val token = requireToken()
        val resolvedSha = sha ?: getSha(path) ?: return@withContext
        val payload = buildJsonObject {
            put("message", message)
            put("sha", resolvedSha)
            put("branch", s.effectiveBranch)
        }
        val response = request(
            Request.Builder()
                .url("$API/repos/${seg(s.owner)}/${seg(s.repo)}/contents/${encodePath(path)}")
                .header("Authorization", "Bearer $token")
                .header("Accept", ACCEPT)
                .header("X-GitHub-Api-Version", API_VERSION)
                .header("User-Agent", USER_AGENT)
                .tag(SkipApiCallLogging::class.java, SkipApiCallLogging)
                .delete(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
        )
        response.use { result ->
            if (result.code == 404) return@withContext
            val body = result.body?.string().orEmpty()
            if (!result.isSuccessful) throw GitHubRepoException(githubError(result.code, body))
        }
    }

    private fun getJsonObject(path: String, token: String): JsonObject {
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
            if (!result.isSuccessful) throw GitHubRepoException(githubError(result.code, body))
            return runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                ?: throw GitHubRepoException("GitHub 返回了无法解析的响应")
        }
    }

    private fun request(request: Request): Response =
        runCatching { client.newCall(request).execute() }
            .getOrElse { throw GitHubRepoException("GitHub 请求失败：${it.message ?: it.javaClass.simpleName}") }

    private fun requireToken(): String =
        settingsStore.pat() ?: throw GitHubRepoException("请先保存 GitHub Token")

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

    private fun encodePath(path: String): String = path.split('/').filter { it.isNotEmpty() }.joinToString("/") { seg(it) }

    private companion object {
        const val API = "https://api.github.com"
        const val ACCEPT = "application/vnd.github+json"
        const val RAW_ACCEPT = "application/vnd.github.raw+json"
        const val API_VERSION = "2022-11-28"
        const val USER_AGENT = "MoRead"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
