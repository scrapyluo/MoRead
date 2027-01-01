package com.mozhi.reader.ai.stage

import android.content.Context
import com.mozhi.reader.ai.client.AiClientFactory
import com.mozhi.reader.ai.client.ChatMessage
import com.mozhi.reader.ai.client.ChatRole
import com.mozhi.reader.core.database.entity.ModelRole
import com.mozhi.reader.core.stage.*
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** 一个窗口只包含本窗段落与上一窗末尾；承接文字永远不参与标注。 */
data class StageDirectorWindow(val paragraphs: List<StageParagraph>, val continuation: String) {
    val paragraphRange: IntRange get() = paragraphs.first().index..paragraphs.last().index
}

object StageDirectorWindows {
    const val TARGET_CHARS = 1600
    const val MAX_CHARS = 1800
    const val CONTINUATION_CHARS = 400

    fun split(body: String): List<StageDirectorWindow> {
        val windows = mutableListOf<StageDirectorWindow>()
        var current = mutableListOf<StageParagraph>()
        var length = 0
        var continuation = ""
        fun flush() {
            if (current.isEmpty()) return
            windows += StageDirectorWindow(current.toList(), continuation)
            continuation = current.joinToString("\n") { it.text }.takeLast(CONTINUATION_CHARS)
            current = mutableListOf()
            length = 0
        }
        for (paragraph in StageDirections.paragraphs(body)) {
            // 超长单段无法同时满足段落边界与窗口上限，保留本地规则，不硬切或外泄半段。
            if (paragraph.text.length > MAX_CHARS) { flush(); continuation = ""; continue }
            val added = paragraph.text.length + if (current.isEmpty()) 0 else 1
            if (current.isNotEmpty() && length + added > TARGET_CHARS) flush()
            current += paragraph
            length += paragraph.text.length + if (current.size == 1) 0 else 1
        }
        flush()
        return windows
    }
}

/** 宽容外层包装，严格核对段号、封闭枚举和摘录；单条错误不连带丢弃其余条目。 */
object StageDirectorParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(raw: String, paragraphRange: IntRange, paragraphs: List<StageParagraph>): StageDirectorResult? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end < start) return null
        val root = runCatching { json.parseToJsonElement(raw.substring(start, end + 1)) as? JsonObject }.getOrNull() ?: return null
        if (root["scenes"] !is JsonArray && root["key"] !is JsonArray) return null
        val allowed = paragraphs.filter { it.index in paragraphRange }.associateBy { it.index }
        val scenes = linkedMapOf<Int, StageDirection>()
        for (element in root["scenes"] as? JsonArray ?: JsonArray(emptyList())) {
            val value = element as? JsonObject ?: continue
            val p = (value["p"] as? JsonPrimitive)?.intOrNull ?: continue
            if (p !in allowed) continue
            val direction = StageDirection(
                p, enumValue<StageSetting>(value["setting"]), enumValue<StageTime>(value["time"]),
                enumValue<StageWeatherCue>(value["weather"]), enumValue<StageMood>(value["mood"]), enumValue<StageLight>(value["light"])
            )
            // 同段以最后一条为准；全空或未知标签不产生变化点。
            scenes.remove(p)
            if (direction != StageDirection(p)) scenes[p] = direction
        }
        val keys = linkedMapOf<Int, StageKeyLine>()
        for (element in root["key"] as? JsonArray ?: JsonArray(emptyList())) {
            val value = element as? JsonObject ?: continue
            val p = (value["p"] as? JsonPrimitive)?.intOrNull ?: continue
            val paragraph = allowed[p] ?: continue
            val quote = (value["quote"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: continue
            if (quote.isNotEmpty() && quote.codePointCount(0, quote.length) <= StageFigures.POSTER_MAX && paragraph.text.contains(quote)) {
                keys[p] = StageKeyLine(p, quote)
            }
        }
        return StageDirectorResult(scenes.values.sortedBy { it.paragraph }, keys.values.sortedBy { it.paragraph })
    }

    private inline fun <reified T : Enum<T>> enumValue(element: JsonElement?): T? =
        (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { name -> enumValues<T>().firstOrNull { it.name == name } }
}

/** 可选的场景增益；配置、请求、缓存失败均静默回落，日志不记录正文或密钥。 */
@Singleton
class StageDirector @Inject constructor(
    private val clientFactory: dagger.Lazy<AiClientFactory>,
    private val promptResolver: com.mozhi.reader.ai.prompt.SystemPromptResolver,
    @ApplicationContext private val context: Context
) {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun cached(bookId: Long, chapterIndex: Int, body: String): StageDirectorResult? =
        cached(bookId, chapterIndex, body, promptResolver.revision(listOf("stage.director")))

    private fun cached(bookId: Long, chapterIndex: Int, body: String, promptRevision: String): StageDirectorResult? = try {
        val raw = cacheFile(bookId, chapterIndex, body, promptRevision).takeIf { it.isFile }?.readText()
        val root = raw?.let { json.parseToJsonElement(it) as? JsonObject }
        if (raw == null || (root?.get("bodySha256") as? JsonPrimitive)?.content != digest(body)) null
        else {
            val paragraphs = StageDirections.paragraphs(body)
            StageDirectorParser.parse(raw, paragraphs.indices, paragraphs)
        }
    } catch (_: Exception) { null }

    suspend fun direct(bookId: Long, chapterIndex: Int, title: String, body: String, era: StageEra?): StageDirectorResult? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val promptRevision = promptResolver.revision(listOf("stage.director"))
                cached(bookId, chapterIndex, body, promptRevision)?.let { return@withLock it }
                try {
                    val resolved = clientFactory.get().forRole(ModelRole.CHEAP)
                    val directions = mutableListOf<StageDirection>()
                    val keyLines = mutableListOf<StageKeyLine>()
                    val systemPrompt = promptResolver.render("stage.director")
                    for (window in StageDirectorWindows.split(body)) {
                        val raw = resolved.client.chat(
                            listOf(ChatMessage(ChatRole.SYSTEM, systemPrompt), ChatMessage(ChatRole.USER, userPrompt(title, era, window))),
                            options = resolved.options
                        )
                        val parsed = StageDirectorParser.parse(raw, window.paragraphRange, window.paragraphs) ?: return@withLock null
                        directions += parsed.directions
                        keyLines += parsed.keyLines
                    }
                    val result = StageDirectorResult(directions, keyLines)
                    // 缓存写失败也保留本次已核对的结果；临时文件与目标在同一目录。
                    runCatching { writeCache(bookId, chapterIndex, body, result, promptRevision) }
                    result
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
        }

    private fun cacheFile(bookId: Long, chapterIndex: Int, body: String, promptRevision: String): File =
        File(context.filesDir, "stage-director/$bookId/$chapterIndex-${body.hashCode().toUInt().toString(16)}-${promptRevision.take(12)}.json")

    private fun digest(body: String): String = MessageDigest.getInstance("SHA-256")
        .digest(body.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun writeCache(bookId: Long, chapterIndex: Int, body: String, result: StageDirectorResult, promptRevision: String) {
        val file = cacheFile(bookId, chapterIndex, body, promptRevision)
        check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        val payload = buildJsonObject {
            put("bodySha256", digest(body))
            putJsonArray("scenes") {
                for (d in result.directions) addJsonObject {
                    put("p", d.paragraph)
                    d.setting?.let { put("setting", it.name) }; d.time?.let { put("time", it.name) }
                    d.weather?.let { put("weather", it.name) }; d.mood?.let { put("mood", it.name) }; d.light?.let { put("light", it.name) }
                }
            }
            putJsonArray("key") { for (key in result.keyLines) addJsonObject { put("p", key.paragraph); put("quote", key.quote) } }
        }
        val tmp = File(file.path + ".tmp")
        try {
            tmp.outputStream().use { stream ->
                stream.write(json.encodeToString(JsonObject.serializer(), payload).toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }

    internal fun userPrompt(title: String, era: StageEra?, window: StageDirectorWindow): String = buildString {
        append("章节标题：").append(title).append("\n年代提示：").append(era?.name ?: "未知").append('\n')
        if (window.continuation.isNotEmpty()) {
            append("上一窗末尾（仅供承接，不要标注）：\n").append(window.continuation).append("\n\n")
        }
        append("本窗口段落（段号从 0 开始，只标注以下段号）：\n")
        for (paragraph in window.paragraphs) append('[').append(paragraph.index).append("] ").append(paragraph.text).append('\n')
    }

    companion object {
        val SYSTEM_PROMPT: String get() = com.mozhi.reader.ai.prompt.SystemPromptCatalog.defaultTemplate("stage.director")
    }
}
