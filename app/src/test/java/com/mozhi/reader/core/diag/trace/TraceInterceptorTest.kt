package com.mozhi.reader.core.diag.trace

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.mozhi.reader.core.diag.ApiCallLogInterceptor
import com.mozhi.reader.core.diag.ApiCallLogStore
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceInterceptorTest {
    @Test
    fun `interceptor captures full request and streamed response into trace store`() = runBlocking {
        val root = Files.createTempDirectory("trace-interceptor").toFile()
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val context = mockk<Context>()
            every { context.filesDir } returns root
            val prefs = PreferenceDataStoreFactory.create(scope = scope) {
                File(root, "prefs.preferences_pb")
            }
            val traceStore = SessionTraceStore(context, prefs)
            traceStore.setEnabled(true)
            val logStore = mockk<ApiCallLogStore>(relaxed = true)
            every { logStore.recordingEnabled } returns false
            val sse = "data: {\"id\":\"r1\",\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":3}}\n\ndata: [DONE]\n"
            val client = OkHttpClient.Builder()
                .addInterceptor(ApiCallLogInterceptor(logStore, traceStore))
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(sse.toResponseBody("text/event-stream".toMediaType()))
                        .build()
                }
                .build()
            val request = Request.Builder()
                .url("https://relay.example/v1/chat/completions")
                .post("""{"model":"gpt-test","stream":true,"messages":[{"role":"user","content":"hi"}]}""".toRequestBody("application/json".toMediaType()))
                .tag(ApiTraceRequestTag::class.java, ApiTraceRequestTag(ApiTraceContext(9L, TracePurpose.MAIN_ANSWER)))
                .build()
            val body = client.newCall(request).execute().use { it.body!!.string() }
            assertEquals(sse, body)
            val summary = traceStore.listSummaries().single()
            assertEquals(9L, summary.conversationId)
            assertEquals(1, summary.callCount)
            assertEquals(12L, summary.usage.inputTokens)
            assertEquals(3L, summary.usage.outputTokens)
            val dir = traceStore.traceDir(9L, summary.traceId)
            val call = File(dir, "calls").listFiles()!!.single()
            assertTrue(File(call, "request.json").let { if (it.exists()) it.readText() else "<missing>" }, File(call, "request.json").let { it.exists() && it.readText().contains("gpt-test") })
            assertTrue(File(call, "response.sse").readText().contains("[DONE]"))
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }
}
