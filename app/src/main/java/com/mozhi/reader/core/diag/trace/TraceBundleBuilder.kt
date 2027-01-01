package com.mozhi.reader.core.diag.trace

import android.content.Context
import com.mozhi.reader.BuildConfig
import com.mozhi.reader.core.database.dao.ChatDao
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class TraceBundleException(message: String) : Exception(message)

/**
 * 把一个会话片段打成一个自描述 ZIP。正文在写入前再清洗一次；若仍命中高置信度密钥，
 * 直接拒绝打包，而不是带着密钥去加密上传。
 */
@Singleton
class TraceBundleBuilder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val chatDao: ChatDao,
    private val traceStore: SessionTraceStore
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val compactJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun build(summary: TraceSummary, generatedAt: Long = System.currentTimeMillis()): File {
        val traceDir = traceStore.traceDir(summary.conversationId, summary.traceId)
        val segment = runCatching {
            json.decodeFromString(TraceSegment.serializer(), File(traceDir, "trace.json").readText())
        }.getOrElse { throw TraceBundleException("追踪片段不存在或已损坏") }
        val callDirs = File(traceDir, "calls").listFiles { file -> file.isDirectory }.orEmpty()
        val plans = callDirs.mapNotNull { dir ->
            val meta = runCatching {
                compactJson.decodeFromString(TraceCallMeta.serializer(), File(dir, "meta.json").readText())
            }.getOrNull() ?: return@mapNotNull null
            val request = readAndSanitize(File(dir, "request.json"))
            val responseName = meta.responseFile
                ?: listOf("response.sse", "response.json").firstOrNull { File(dir, it).isFile }
            val response = responseName?.let { readAndSanitize(File(dir, it)) }
            val requestRoot = request?.text?.let { parseObject(it) }
            CallPlan(
                dir = dir,
                meta = meta,
                request = request,
                response = response,
                responseName = responseName,
                model = (requestRoot?.get("model") as? JsonPrimitive)?.contentOrNull
                    ?: Regex("/models/([^/:?]+)").find(meta.url)?.groupValues?.getOrNull(1),
                messageCount = (requestRoot?.get("messages") as? JsonArray)?.size
                    ?: (requestRoot?.get("input") as? JsonArray)?.size,
                toolCount = (requestRoot?.get("tools") as? JsonArray)?.size
            )
        }.sortedBy { it.meta.startedAt }

        val calls = plans.mapIndexed { index, plan ->
            val usage = TraceUsageParser.summarize(plan.meta.usage)
            TraceCallIndex(
                index = index + 1,
                startedAt = plan.meta.startedAt,
                purpose = plan.meta.displayPurpose(),
                status = plan.meta.status,
                streaming = plan.meta.streaming,
                durationMs = plan.meta.durationMs,
                ttftMs = plan.meta.ttftMs,
                model = plan.model,
                messageCount = plan.messageCount,
                toolCount = plan.toolCount,
                requestBytes = plan.meta.requestBytes,
                responseBytes = plan.meta.responseBytes,
                requestTruncated = plan.meta.requestTruncated,
                responseTruncated = plan.meta.responseTruncated,
                responseIncomplete = plan.meta.responseIncomplete || (plan.meta.responseFile != null && plan.response == null),
                finishReason = plan.meta.finishReason,
                providerRequestId = plan.meta.providerRequestId,
                usage = usage,
                usageMissing = !TraceUsageParser.hasUsage(plan.meta.usage),
                redactions = plan.meta.redactions + plan.extraRedactions(),
                requestFile = plan.request?.let { "calls/${index + 1}/request.json" },
                responseFile = plan.response?.let { "calls/${index + 1}/$it" },
                error = plan.meta.error
            )
        }
        val usage = calls.fold(TraceUsageSummary()) { total, call -> total.plus(call.usage) }
        val conversation = chatDao.getConversation(summary.conversationId)
        val messages = chatDao.getMessages(summary.conversationId).map { message ->
            TraceMessageIndex(
                id = message.id,
                role = message.role,
                createdAt = message.createdAt,
                clientRoundId = message.clientRoundId,
                contentLength = message.content.length,
                toolNames = toolNames(message.toolCallsJson)
            )
        }
        val conversationInfo = TraceConversationInfo(
            id = summary.conversationId,
            title = conversation?.title ?: "会话 #${summary.conversationId}",
            type = conversation?.type ?: "UNKNOWN",
            bookId = conversation?.bookId,
            personaId = conversation?.personaId,
            createdAt = conversation?.createdAt,
            updatedAt = conversation?.updatedAt
        )
        val manifest = TraceManifest(
            traceId = segment.traceId,
            appVersion = BuildConfig.VERSION_NAME,
            generatedAt = generatedAt,
            captureStartedAt = segment.startedAt,
            captureComplete = segment.captureComplete,
            conversation = conversationInfo,
            callCount = calls.size,
            purposeCounts = calls.groupingBy { it.purpose.wire }.eachCount(),
            usage = usage,
            usageMissingCalls = calls.count { it.usageMissing },
            incompleteCalls = calls.count { it.responseIncomplete },
            truncatedCalls = calls.count { it.requestTruncated || it.responseTruncated },
            redactions = calls.sumOf { it.redactions },
            calls = calls,
            messages = messages
        )

        val dir = File(context.cacheDir, "trace-bundles").apply { mkdirs() }
        val zip = File(dir, "${segment.traceId}-$generatedAt.zip")
        runCatching {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zip))).use { out ->
                out.writeText("manifest.json", json.encodeToString(TraceManifest.serializer(), manifest))
                out.writeText("index.json", json.encodeToString(TraceIndex.serializer(), TraceIndex(traceId = segment.traceId, calls = calls)))
                out.writeText("summary.md", summaryMarkdown(manifest))
                out.writeText("README.md", BUNDLE_README)
                out.writeText("messages.json", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(TraceMessageIndex.serializer()), messages))
                plans.forEachIndexed { index, plan ->
                    val prefix = "calls/${index + 1}"
                    val meta = plan.meta.copy(
                        purpose = plan.meta.displayPurpose(),
                        redactions = plan.meta.redactions + plan.extraRedactions(),
                        requestFile = plan.request?.let { "request.json" },
                        responseFile = plan.response?.let { plan.responseName }
                    )
                    out.writeText("$prefix/meta.json", json.encodeToString(TraceCallMeta.serializer(), meta))
                    plan.request?.let { out.writeText("$prefix/request.json", it.text) }
                    plan.response?.let { out.writeText("$prefix/${plan.responseName}", it.text) }
                }
            }
        }.onFailure { zip.delete() }
        return zip
    }

    private data class TextFile(val text: String, val redactions: Int)

    private data class CallPlan(
        val dir: File,
        val meta: TraceCallMeta,
        val request: TextFile?,
        val response: TextFile?,
        val responseName: String?,
        val model: String?,
        val messageCount: Int?,
        val toolCount: Int?
    ) {
        fun extraRedactions(): Int = (request?.redactions ?: 0) + (response?.redactions ?: 0)
    }

    private fun readAndSanitize(file: File): TextFile? {
        if (!file.isFile) return null
        val raw = runCatching { file.readText() }.getOrNull() ?: return null
        val sanitized = TraceSanitizer.sanitize(raw)
        if (TraceSanitizer.hasHighConfidenceSecret(sanitized.text)) {
            throw TraceBundleException("检测到疑似 API Key，已阻止打包：${file.name}")
        }
        return TextFile(sanitized.text, sanitized.redactions)
    }

    private fun parseObject(text: String): JsonObject? =
        runCatching { compactJson.parseToJsonElement(text) as? JsonObject }.getOrNull()

    private fun toolNames(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            (compactJson.parseToJsonElement(raw) as? JsonArray).orEmpty().mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                (obj["name"] as? JsonPrimitive)?.contentOrNull
                    ?: ((obj["function"] as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull
            }
        }.getOrDefault(emptyList())
    }

    private fun ZipOutputStream.writeText(path: String, text: String) {
        putNextEntry(ZipEntry(path))
        write(text.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun summaryMarkdown(manifest: TraceManifest): String = buildString {
        appendLine("# 会话追踪 ${manifest.traceId}")
        appendLine()
        appendLine("- 会话：${manifest.conversation.title}（${manifest.conversation.type}）")
        appendLine("- 生成时间：${manifest.generatedAt}")
        appendLine("- 捕获：${if (manifest.captureComplete) "已完成" else "仍在记录/快照"}")
        appendLine("- 调用数：${manifest.callCount}；缺失 usage：${manifest.usageMissingCalls}；不完整：${manifest.incompleteCalls}")
        appendLine("- 用量合计：input=${manifest.usage.inputTokens ?: "—"} output=${manifest.usage.outputTokens ?: "—"} cached=${manifest.usage.cachedTokens ?: "—"} reasoning=${manifest.usage.reasoningTokens ?: "—"}")
        appendLine()
        appendLine("| # | 时间 | 用途 | 模型 | 状态 | 耗时 | TTFT | input | output | cached | reasoning | 请求 | 消息/工具 | 响应 | 标志 |")
        appendLine("|---:|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|---|")
        manifest.calls.forEach { call ->
            appendLine(
                "| ${call.index} | ${call.startedAt} | ${call.purpose.wire} | ${call.model ?: "—"} | ${call.status} | " +
                    "${call.durationMs ?: "—"} | ${call.ttftMs ?: "—"} | ${call.usage.inputTokens ?: "—"} | " +
                    "${call.usage.outputTokens ?: "—"} | ${call.usage.cachedTokens ?: "—"} | ${call.usage.reasoningTokens ?: "—"} | " +
                    "${call.requestBytes} | ${call.messageCount ?: "—"}/${call.toolCount ?: "—"} | ${call.responseBytes} | " +
                    listOfNotNull(
                        if (call.usageMissing) "usage缺失" else null,
                        if (call.responseIncomplete) "不完整" else null,
                        if (call.requestTruncated || call.responseTruncated) "截断" else null
                    ).joinToString(",").ifBlank { "—" } + " |"
            )
        }
    }

    private companion object {
        val BUNDLE_README = """
            # MoRead 会话追踪包

            本包由墨知 App 生成，内容为一次会话的完整文本 AI 调用记录。它可能包含书籍正文、
            用户笔记、角色设定和模型输出，请勿公开分享。

            ## 目录

            - `manifest.json`：会话元数据、调用索引、usage 合计、标志位。
            - `index.json`：逐调用摘要（用途、模型、token、字节数、文件路径）。
            - `summary.md`：便于人读的逐调用表格。
            - `messages.json`：消息索引（不含正文，正文在各次请求/响应里）。
            - `calls/NNNN/request.json`：实际发送的完整请求体。
            - `calls/NNNN/response.sse` 或 `response.json`：实际收到的响应。
            - `calls/NNNN/meta.json`：状态、耗时、TTFT、finishReason、原始 usage、标志位。

            ## 分析建议

            1. 按 `purpose` 拆分成本：`main_answer`（最终回答轮）、`main_tool_round`（主模型工具轮）、
               `tool_planner`、`rerank`、`embedding`、`rolling_summary`、`memory_consolidation`、
               `reply_suggestion`。
            2. 对同一回合按时间排序，比较每轮 `input` token 和请求体大小，找出重复历史、
               工具结果膨胀或 planner 额外开销。
            3. 检查 system、工具 schema、历史消息、工具结果各自占请求体的比例。
            4. 检查 `usage` 原始字段：`cached_tokens` 命中率、`reasoning_tokens` 占比；
               缺失 usage 的调用只能估算，不要伪造精确值。注意 `input` 的口径因方言而异：
               OpenAI 的 `prompt_tokens` 通常包含 cached 子集，Claude 的 `input_tokens`
               不含 cache read/creation；请以 `calls/NNNN/meta.json` 里的原始 usage 为准。
            5. 检查重试、失败、截断（`requestTruncated`/`responseTruncated`）和未完成响应。
            6. 对照项目代码：`AgentLoop`、`CompanionContextBuilder`、工具结果折叠、
               `RollingSummarizer`、`MemoryConsolidator`、`ReplySuggestionService`。

            注意：本包只能反映 App 发出和收到的内容；中转平台在服务端追加的提示词、
            实际路由的模型和计费口径不在此包中。
        """.trimIndent()
    }
}
