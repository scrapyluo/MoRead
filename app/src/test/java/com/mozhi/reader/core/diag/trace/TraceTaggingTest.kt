package com.mozhi.reader.core.diag.trace

import com.mozhi.reader.ai.client.ChatMessage
import com.mozhi.reader.ai.client.ChatOptions
import com.mozhi.reader.ai.client.ChatRole
import com.mozhi.reader.ai.client.OpenAiCompatClient
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class TraceTaggingTest {
    @Test
    fun `openai client attaches trace context to the outgoing request`() = runBlocking {
        var tag: ApiTraceRequestTag? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                tag = chain.request().tag(ApiTraceRequestTag::class.java)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"choices":[{"message":{"role":"assistant","content":"ok"}}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val api = OpenAiCompatClient(
            baseUrl = "https://relay.example/v1",
            apiKey = "not-a-real-key",
            model = "gpt-test",
            httpClient = client
        )
        val answer = api.chat(
            listOf(ChatMessage(ChatRole.USER, "hi")),
            ChatOptions(trace = ApiTraceContext(42L, TracePurpose.MAIN_ANSWER, roundId = "r1"))
        )
        assertEquals("ok", answer)
        assertNotNull(tag)
        assertEquals(42L, tag!!.context.conversationId)
        assertEquals(TracePurpose.MAIN_ANSWER, tag!!.context.purpose)
    }
}
