package com.mozhi.reader.core.diag.trace

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTraceClientTest {
    @Test
    fun `public repository is rejected before upload`() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"private":false,"default_branch":"main"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val settings = mockk<GitHubTraceSettingsStore>()
        coEvery { settings.current() } returns GitHubTraceSettings("o", "r", "main", "traces")
        every { settings.pat() } returns "fine-grained-pat"
        val client = GitHubTraceClient(http, settings)
        val error = runCatching { client.testConnection() }.exceptionOrNull()
        assertTrue(error is GitHubTraceException)
        assertTrue(error!!.message!!.contains("私有"))
    }

    @Test
    fun `upload writes only opaque encrypted path to a verified private repo`() = runBlocking {
        val dir = Files.createTempDirectory("github-trace").toFile()
        try {
            val encrypted = File(dir, "tr_test.enc").apply { writeText("ciphertext") }
            var putRequest: Request? = null
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val path = request.url.encodedPath
                val response = when {
                    request.method == "PUT" -> {
                        putRequest = request
                        Response.Builder()
                            .request(request).protocol(Protocol.HTTP_1_1).code(201).message("Created")
                            .body("""{"content":{"html_url":"https://github.com/o/r/blob/main/x"},"commit":{"sha":"abc"}}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    path == "/repos/o/r" -> Response.Builder()
                        .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("""{"private":true,"default_branch":"main","permissions":{"push":true}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    path == "/repos/o/r/branches/main" -> Response.Builder()
                        .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("""{"name":"main"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    path.startsWith("/repos/o/r/contents/") && request.method == "GET" -> Response.Builder()
                        .request(request).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                        .body("""{"message":"Not Found"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    else -> error("unexpected ${request.method} $path")
                }
                response
            }.build()
            val settings = mockk<GitHubTraceSettingsStore>()
            coEvery { settings.current() } returns GitHubTraceSettings("o", "r", "main", "traces")
            every { settings.pat() } returns "fine-grained-pat"
            val client = GitHubTraceClient(http, settings)
            val result = client.upload(encrypted, "tr_test")
            assertTrue(result.path.startsWith("traces/"))
            assertTrue(result.path.endsWith("/tr_test.enc"))
            assertFalse(result.path.contains("测试"))
            assertEquals("https://github.com/o/r/blob/main/x", result.htmlUrl)
            val request = putRequest!!
            assertEquals("Bearer fine-grained-pat", request.header("Authorization"))
            assertTrue(request.url.encodedPath.endsWith("/tr_test.enc"))
            val body = okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            assertTrue(body.contains("Add encrypted API trace tr_test"))
            assertFalse(body.contains("fine-grained-pat"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
