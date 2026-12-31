package com.mozhi.reader.core.diag

import com.mozhi.reader.core.diag.trace.ApiTraceRequestTag
import com.mozhi.reader.core.diag.trace.SessionTraceStore
import com.mozhi.reader.core.diag.trace.TraceResponseTee
import com.mozhi.reader.core.diag.trace.TraceSanitizer
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.booleanOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.Sink
import okio.Timeout
import okio.buffer

/**
 * 挂在共享 OkHttpClient 上的应用级拦截器，覆盖全部 AI 请求（四方言聊天、embedding、
 * TTS/生图、模型目录、测连）。开关关闭时零开销直通。
 *
 * 带 ApiTraceRequestTag 的请求走会话级完整追踪：请求体保存到 16 MB 上限，响应体由
 * TraceResponseTee 在应用消费时旁路写入，绝不提前读取。其余请求仍走轻量诊断日志。
 */
@Singleton
class ApiCallLogInterceptor @Inject constructor(
    private val store: ApiCallLogStore,
    private val traceStore: SessionTraceStore
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.tag(SkipApiCallLogging::class.java) != null) {
            return chain.proceed(request)
        }

        val startedAt = System.currentTimeMillis()
        val startNanos = System.nanoTime()
        val traceContext = request.tag(ApiTraceRequestTag::class.java)?.context
        val traceWriter = if (traceContext != null && traceStore.recordingEnabled) {
            val snapshot = traceRequestSnapshot(request)
            traceStore.startCall(
                context = traceContext,
                method = request.method,
                url = TraceSanitizer.sanitizeUrl(request.url.toString()),
                streaming = snapshot.streaming,
                requestBody = snapshot.text,
                requestBytes = snapshot.bytes,
                requestTruncated = snapshot.truncated,
                redactions = snapshot.redactions,
                startedAtNanos = startNanos
            )
        } else {
            null
        }

        if (traceWriter != null) {
            val response = try {
                chain.proceed(request)
            } catch (error: IOException) {
                traceWriter.fail(error)
                throw error
            }
            val contentType = response.body?.contentType()?.toString()
                ?: response.header("Content-Type")
            val streaming = contentType.orEmpty().contains("event-stream", ignoreCase = true)
            traceWriter.setStreaming(streaming)
            traceWriter.setStatus(response.code)
            traceWriter.setProviderRequestId(
                response.header("x-request-id")
                    ?: response.header("request-id")
                    ?: response.header("openai-request-id")
            )
            if (response.body == null) {
                traceWriter.finishFromClose()
                return response
            }
            return TraceResponseTee.wrap(response, traceWriter)
        }

        if (!store.recordingEnabled) return chain.proceed(request)

        val url = redactSensitiveQuery(request.url.toString())
        val (requestPreview, requestBytes) = requestSnapshot(request)

        val response = try {
            chain.proceed(request)
        } catch (error: IOException) {
            store.record(
                ApiCallLogEntry(
                    timestamp = startedAt,
                    method = request.method,
                    url = url,
                    status = 0,
                    durationMs = elapsedMs(startNanos),
                    requestBytes = requestBytes,
                    requestPreview = requestPreview,
                    error = describe(error)
                )
            )
            throw error
        }

        val contentType = response.body?.contentType()?.toString()
            ?: response.header("Content-Type")
        val streaming = contentType.orEmpty().contains("event-stream", ignoreCase = true)
        val responsePreview = when {
            streaming -> null
            isTextLike(contentType) -> runCatching {
                clipPreview(response.peekBody(RESPONSE_PEEK_BYTES).string(), PREVIEW_CHARS)
            }.getOrNull()
            else -> null
        }
        store.record(
            ApiCallLogEntry(
                timestamp = startedAt,
                method = request.method,
                url = url,
                status = response.code,
                durationMs = elapsedMs(startNanos),
                streaming = streaming,
                requestBytes = requestBytes,
                requestPreview = requestPreview,
                responseType = contentType,
                responsePreview = responsePreview
            )
        )
        return response
    }

    private data class TraceSnapshot(
        val text: String?,
        val bytes: Long,
        val truncated: Boolean,
        val redactions: Int,
        val streaming: Boolean
    )

    private fun traceRequestSnapshot(request: Request): TraceSnapshot {
        val body = request.body ?: return TraceSnapshot(null, 0, false, 0, request.url.toString().contains("stream"))
        val declared = runCatching { body.contentLength() }.getOrDefault(-1L)
        if (body.isDuplex() || body.isOneShot() || !isTextLike(body.contentType()?.toString())) {
            return TraceSnapshot(null, declared.coerceAtLeast(0), declared > 0, 0, request.url.toString().contains("stream"))
        }
        val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        val buffer = Buffer()
        var total = 0L
        val limited = object : Sink {
            override fun write(source: Buffer, byteCount: Long) {
                total += byteCount
                val room = MAX_TRACE_REQUEST_BYTES - buffer.size
                val take = if (room <= 0) 0 else minOf(byteCount, room)
                if (take > 0) buffer.write(source, take)
                if (take < byteCount) source.skip(byteCount - take)
            }

            override fun flush() = Unit
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
        runCatching { limited.buffer().use { body.writeTo(it) } }
        val stored = buffer.size.toLong()
        val text = buffer.readString(charset)
        val sanitized = TraceSanitizer.sanitize(text)
        val streaming = runCatching {
            val root = kotlinx.serialization.json.Json.parseToJsonElement(sanitized.text) as? kotlinx.serialization.json.JsonObject
            (root?.get("stream") as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull == true
        }.getOrDefault(false) || request.url.toString().contains("streamGenerateContent", ignoreCase = true)
        return TraceSnapshot(
            text = sanitized.text,
            bytes = total,
            truncated = total > stored,
            redactions = sanitized.redactions,
            streaming = streaming
        )
    }

    private fun requestSnapshot(request: Request): Pair<String?, Long> {
        val body = request.body ?: return null to 0L
        val declared = try {
            body.contentLength()
        } catch (_: Exception) {
            -1L
        }
        if (body.isDuplex() || body.isOneShot()) return "（一次性请求体，未记录）" to declared
        if (!isTextLike(body.contentType()?.toString())) return "（二进制请求体，未记录）" to declared
        if (declared < 0L || declared > MAX_SNAPSHOT_BODY_BYTES) {
            return "（请求体过大，未记录）" to declared
        }
        return try {
            val buffer = Buffer()
            body.writeTo(buffer)
            val size = buffer.size
            val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
            val text = buffer.readString(minOf(size, REQUEST_PEEK_BYTES), charset)
            val preview = if (size > REQUEST_PEEK_BYTES) {
                text + "\n…（已截断，请求体共 $size 字节）"
            } else {
                text
            }
            preview to size
        } catch (_: Exception) {
            null to declared
        }
    }

    private fun isTextLike(contentType: String?): Boolean {
        val type = contentType?.lowercase() ?: return false
        return "json" in type || type.startsWith("text") || "xml" in type || "urlencoded" in type
    }

    private fun describe(error: IOException): String {
        val name = error.javaClass.simpleName
        val message = error.message?.takeIf { it.isNotBlank() }
        return if (message == null) name else "$name：$message"
    }

    private fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / 1_000_000

    private companion object {
        const val REQUEST_PEEK_BYTES = 2048L
        const val MAX_SNAPSHOT_BODY_BYTES = 1024L * 1024L
        const val MAX_TRACE_REQUEST_BYTES = 16 * 1024 * 1024
        const val RESPONSE_PEEK_BYTES = 8192L
        const val PREVIEW_CHARS = 4000
    }
}


/** 标记不应进入诊断日志的请求（备份、媒体等大体积流式传输）。 */
object SkipApiCallLogging
