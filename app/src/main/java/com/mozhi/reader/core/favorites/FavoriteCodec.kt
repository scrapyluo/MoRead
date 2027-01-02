package com.mozhi.reader.core.favorites

import com.mozhi.reader.core.database.entity.MessageEntity
import com.mozhi.reader.core.library.MessageAttachment
import java.io.File
import java.security.MessageDigest

internal object FavoriteCodec {
    private val tokenRegex = Regex("asset:([A-Za-z0-9_-]+)")

    /** 把快照消息还原成与本地聊天页相同的 MessageEntity 列表（id 仅用于列表 key）。 */
    fun toMessageEntities(
        snapshot: FavoriteSnapshot,
        assetFiles: Map<String, File>,
        filesDir: File
    ): List<MessageEntity> = snapshot.messages.mapIndexed { index, message ->
        val absolute = { id: String -> assetFiles[id]?.absolutePath }
        val relative = { id: String ->
            assetFiles[id]?.let { file ->
                runCatching { file.toRelativeString(filesDir) }.getOrDefault(file.absolutePath)
            }
        }
        val attachments = message.attachments.mapNotNull { attachment ->
            val id = attachment.asset.removePrefix("asset:")
            val path = relative(id) ?: return@mapNotNull null
            MessageAttachment(
                type = attachment.type,
                path = path,
                mime = attachment.mime,
                name = attachment.name
            )
        }
        MessageEntity(
            id = (index + 1).toLong(),
            conversationId = 0,
            role = message.role,
            content = replaceTokens(message.content, { id -> absolute(id) }, "（资源缺失）"),
            toolCallsJson = message.toolCallsJson?.let { replaceTokens(it, { id -> absolute(id) }, "") },
            toolCallId = message.toolCallId,
            tokenUsage = message.tokenUsage,
            createdAt = message.createdAt,
            editedAt = message.editedAt,
            attachmentsJson = MessageAttachment.encode(attachments),
            reasoningContent = message.reasoningContent?.let { replaceTokens(it, { id -> absolute(id) }, "（资源缺失）") },
            clientRoundId = message.clientRoundId,
            sourceBookIdsJson = message.sourceBookIdsJson,
            inputTokens = message.inputTokens,
            outputTokens = message.outputTokens,
            generationTimeMs = message.generationTimeMs,
            uiStateJson = message.uiStateJson?.let { replaceTokens(it, { id -> absolute(id) }, "") },
            uiContextJson = message.uiContextJson?.let { replaceTokens(it, { id -> absolute(id) }, "") },
            relatedRoundIdsJson = message.relatedRoundIdsJson,
            sourceScopeChapterIndex = message.sourceScopeChapterIndex,
            sourceScopeCharOffset = message.sourceScopeCharOffset
        )
    }

    fun replaceTokens(text: String, resolve: (String) -> String?, missing: String): String =
        tokenRegex.replace(text) { match ->
            val id = match.groupValues[1]
            resolve(id) ?: missing
        }

    /** 将已知本地路径替换成 asset:<id>；长路径优先，避免前缀互相截断。 */
    fun rewritePaths(text: String, pathToToken: Map<String, String>): String {
        if (pathToToken.isEmpty() || text.isEmpty()) return text
        var result = text
        pathToToken.entries.sortedByDescending { it.key.length }.forEach { (path, token) ->
            if (result.contains(path)) result = result.replace(path, token)
        }
        return result
    }

    /** 在文本里找出现有本地文件路径（用于媒体结果、互动界面里引用的文件）。 */
    fun findLocalPaths(text: String, roots: List<String>): List<String> {
        if (text.isEmpty()) return emptyList()
        val found = linkedSetOf<String>()
        roots.filter { it.isNotBlank() }.sortedByDescending { it.length }.forEach { root ->
            var index = text.indexOf(root)
            while (index >= 0) {
                val end = text.indexOfFirstFrom(index) { ch ->
                    ch == '"' || ch == '\'' || ch == '<' || ch == '>' || ch == ')' ||
                        ch == '\n' || ch == '\r' || ch == '\t' || ch == ' ' || ch == ','
                }.let { if (it < 0) text.length else it }
                val candidate = text.substring(index, end).trimEnd('.', '。', '，', '、', ';', '；')
                if (candidate.length > root.length) found += candidate
                index = text.indexOf(root, index + root.length)
            }
        }
        return found.toList()
    }

    private fun String.indexOfFirstFrom(start: Int, predicate: (Char) -> Boolean): Int {
        for (i in start until length) if (predicate(this[i])) return i
        return -1
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun extensionFor(nameOrPath: String, mime: String?): String {
        val ext = nameOrPath.substringAfterLast('.', "").lowercase()
        if (ext.matches(Regex("[a-z0-9]{1,8}"))) return ext
        return when {
            mime?.startsWith("image/png") == true -> "png"
            mime?.startsWith("image/webp") == true -> "webp"
            mime?.startsWith("image/gif") == true -> "gif"
            mime?.startsWith("image/") == true -> "jpg"
            mime?.startsWith("audio/") == true -> "mp3"
            mime?.startsWith("text/") == true -> "txt"
            else -> "bin"
        }
    }
}
