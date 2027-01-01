package com.mozhi.reader.core.diag.trace

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer
import okio.sink

/**
 * 单次调用的写入器。请求体在创建时已清洗并写入；响应由 TraceResponseTee 在应用读取时
 * 旁路 append，绝不影响原始流。收尾时再清洗响应、提取原始 usage 并原子落 meta。
 */
class TraceCallWriter(
    private val callDir: File,
    initial: TraceCallMeta,
    private val startedAtNanos: Long,
    streaming: Boolean,
    private val onChanged: () -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var meta: TraceCallMeta = initial
    private var streaming: Boolean = streaming
    private var sink: BufferedSink? = null
    private var partFile: File? = null
    private var storedBytes = 0L
    private var totalBytes = 0L
    private var firstByteAtNanos: Long? = null
    private var eof = false
    private var finished = false
    private val finalized = AtomicBoolean(false)

    @Synchronized
    fun writeMeta() {
        runCatching {
            File(callDir, "meta.json").writeText(json.encodeToString(TraceCallMeta.serializer(), meta))
        }
    }

    @Synchronized
    fun setStatus(status: Int) {
        meta = meta.copy(status = status)
        writeMeta()
    }

    @Synchronized
    fun setProviderRequestId(value: String?) {
        if (value.isNullOrBlank()) return
        meta = meta.copy(providerRequestId = value.take(200))
        writeMeta()
    }

    @Synchronized
    fun setStreaming(value: Boolean) {
        streaming = value
        meta = meta.copy(streaming = value)
    }

    @Synchronized
    fun append(bytes: ByteArray) {
        if (finished || bytes.isEmpty()) return
        if (firstByteAtNanos == null) firstByteAtNanos = System.nanoTime()
        totalBytes += bytes.size
        meta = meta.copy(responseBytes = totalBytes)
        val remaining = MAX_RESPONSE_BYTES - storedBytes
        val toWrite = if (remaining <= 0L) 0 else minOf(bytes.size.toLong(), remaining).toInt()
        if (toWrite < bytes.size) {
            meta = meta.copy(responseTruncated = true)
        }
        if (toWrite > 0) {
            runCatching {
                val target = partFile ?: File(callDir, "response.part").also {
                    partFile = it
                    sink = it.sink().buffer()
                }
                sink?.write(bytes, 0, toWrite)
                storedBytes += toWrite
            }
        }
    }

    @Synchronized
    fun markEof() {
        eof = true
        finishLocked()
    }

    /** 响应体被 close 但没有读到 EOF（取消/提前停止）。保留已收到部分并标记不完整。 */
    fun finishFromClose() {
        synchronized(this) {
            finishLocked()
        }
    }

    fun fail(error: Throwable) {
        synchronized(this) {
            if (finished) return
            meta = meta.copy(
                status = 0,
                error = describe(error),
                responseIncomplete = true,
                usageMissing = true
            )
            finishLocked(forceIncomplete = true)
        }
    }

    private fun finishLocked(forceIncomplete: Boolean = false) {
        if (!finalized.compareAndSet(false, true)) return
        finished = true
        runCatching { sink?.close() }
        sink = null
        val now = System.nanoTime()
        val raw = runCatching { partFile?.takeIf(File::exists)?.readBytes()?.toString(Charsets.UTF_8) }
            .getOrNull()
        val terminal = raw?.let(::hasTerminalMarker) == true
        val complete = !forceIncomplete && (eof || terminal)
        val parsed = if (raw != null) TraceUsageParser.parse(raw, streaming) else TraceUsageParser.Parsed(null, null, null)
        var redactions = meta.redactions
        val responseName = if (streaming) "response.sse" else "response.json"
        if (raw != null) {
            val storedRaw = omitEmbeddingVectors(raw)
            val sanitized = TraceSanitizer.sanitize(storedRaw)
            redactions += sanitized.redactions
            runCatching { File(callDir, responseName).writeText(sanitized.text) }
        }
        runCatching { partFile?.delete() }
        partFile = null
        meta = meta.copy(
            finishedAt = System.currentTimeMillis(),
            durationMs = ((now - startedAtNanos) / 1_000_000).coerceAtLeast(0),
            ttftMs = firstByteAtNanos?.let { ((it - startedAtNanos) / 1_000_000).coerceAtLeast(0) },
            responseBytes = totalBytes,
            responseIncomplete = !complete,
            finishReason = parsed.finishReason ?: meta.finishReason,
            responseId = parsed.responseId ?: meta.responseId,
            purpose = if (meta.purpose == TracePurpose.MAIN_ANSWER && parsed.hasToolCalls) {
                TracePurpose.MAIN_TOOL_ROUND
            } else {
                meta.purpose
            },
            usage = parsed.usage,
            usageMissing = !TraceUsageParser.hasUsage(parsed.usage),
            redactions = redactions,
            responseFile = if (raw != null) responseName else null
        )
        writeMeta()
        onChanged()
    }

    /** 嵌入响应里的向量对 token 分析没有价值，只保留维度占位，避免追踪包被浮点数撑大。 */
    private fun omitEmbeddingVectors(raw: String): String {
        if (!meta.url.contains("embed", ignoreCase = true)) return raw
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return raw
        val transformed = transformEmbedding(root)
        return runCatching { json.encodeToString(JsonElement.serializer(), transformed) }.getOrDefault(raw)
    }

    private fun transformEmbedding(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { (key, value) ->
            val isVector = (key == "embedding" || key == "values") &&
                value is JsonArray && value.isNotEmpty() && value.all { it is JsonPrimitive && !it.isString }
            if (isVector) JsonPrimitive("[omitted ${value.size} floats]") else transformEmbedding(value)
        })
        is JsonArray -> JsonArray(element.map(::transformEmbedding))
        else -> element
    }

    private fun hasTerminalMarker(text: String): Boolean =
        text.contains("[DONE]") ||
            text.contains("\"message_stop\"") ||
            text.contains("\"response.completed\"") ||
            text.contains("\"response.incomplete\"") ||
            text.contains("\"response.failed\"")

    private fun describe(error: Throwable): String {
        val name = error.javaClass.simpleName
        val message = error.message?.takeIf { it.isNotBlank() }
        return if (message == null) name else "$name：$message"
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 32L * 1024 * 1024
    }
}

/** 把响应体包成旁路 tee；只读取应用本来要读的字节，不缓冲、不提前消费。 */
object TraceResponseTee {
    fun wrap(response: Response, writer: TraceCallWriter): Response {
        val original = response.body ?: return response
        val body = object : ResponseBody() {
            private var cachedSource: BufferedSource? = null

            override fun contentType() = original.contentType()
            override fun contentLength() = original.contentLength()

            override fun source(): BufferedSource = cachedSource
                ?: TracingSource(original.source(), writer).buffer().also { cachedSource = it }
        }
        return response.newBuilder().body(body).build()
    }

    private class TracingSource(delegate: Source, private val writer: TraceCallWriter) : ForwardingSource(delegate) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            val before = sink.size
            val read = try {
                super.read(sink, byteCount)
            } catch (error: Throwable) {
                writer.finishFromClose()
                throw error
            }
            if (read == -1L) {
                writer.markEof()
                return read
            }
            if (read > 0) {
                val copy = sink.clone()
                copy.skip(before)
                writer.append(copy.readByteArray(read))
            }
            return read
        }

        override fun close() {
            try {
                super.close()
            } finally {
                writer.finishFromClose()
            }
        }
    }
}
