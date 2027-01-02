package com.mozhi.reader.core.favorites

import android.content.Context
import com.mozhi.reader.ai.chat.AiChatRepository
import com.mozhi.reader.ai.companion.LibraryBookScopes
import com.mozhi.reader.ai.persona.PersonaRepository
import com.mozhi.reader.core.cloud.BookDescriptor
import com.mozhi.reader.core.cloud.BookKeys
import com.mozhi.reader.core.database.entity.BookEntity
import com.mozhi.reader.core.database.entity.MessageEntity
import com.mozhi.reader.core.database.entity.PersonaChatAppearanceCodec
import com.mozhi.reader.core.database.entity.chatAppearance
import com.mozhi.reader.core.library.LibraryRepository
import com.mozhi.reader.core.library.MessageAttachment
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 从本地会话构建可上传的完整快照：消息字段 + 资源文件（按内容去重）。 */
@Singleton
class FavoriteSnapshotBuilder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val chatRepository: AiChatRepository,
    private val personaRepository: PersonaRepository,
    private val libraryRepository: LibraryRepository
) {
    suspend fun build(
        conversationId: Long,
        favoriteId: String,
        source: String = "local",
        sourceUpdatedAt: Long? = null
    ): BuiltFavorite? = withContext(Dispatchers.IO) {
        val conversation = chatRepository.getConversation(conversationId) ?: return@withContext null
        val rawMessages = chatRepository.getMessages(conversationId)
        val persona = conversation.personaId?.let { personaRepository.getPersona(it) }
        val personaName = persona?.name?.takeIf(String::isNotBlank) ?: "伴读"

        val scopes = runCatching { LibraryBookScopes.decode(conversation.bookScopesJson) }.getOrDefault(emptyList())
        val book = conversation.bookId?.let { bookId ->
            val revision = scopes.firstOrNull { it.bookId == bookId }?.sourceRevision
            libraryRepository.getBook(bookId)?.let { descriptorOf(it, revision) }
        }
        val favoriteScopes = scopes.map { scope ->
            val scopedBook = libraryRepository.getBook(scope.bookId)
            FavoriteBookScope(
                bookKey = scopedBook?.let { BookKeys.forTitle(it.title) },
                title = scope.title,
                sourceRevision = scope.sourceRevision,
                maxChapterIndex = scope.maxChapterIndex,
                maxCharOffset = scope.maxCharOffset
            )
        }

        val assets = LinkedHashMap<String, FavoriteAssetBytes>() // assetId -> bytes
        val pathToToken = LinkedHashMap<String, String>()
        val missing = LinkedHashSet<String>()

        fun register(path: String, mimeHint: String? = null): String? {
            val file = File(path)
            if (!file.isFile) {
                missing += file.name.ifBlank { "未知文件" }
                return null
            }
            pathToToken[path]?.let { return it }
            if (file.length() > MAX_ASSET_BYTES) {
                missing += file.name
                return null
            }
            val bytes = runCatching { file.readBytes() }.getOrNull()
            if (bytes == null) {
                missing += file.name
                return null
            }
            val sha = FavoriteCodec.sha256Hex(bytes)
            val id = sha.take(ASSET_ID_LENGTH)
            val ext = FavoriteCodec.extensionFor(file.name, mimeHint)
            val asset = assets.getOrPut(id) {
                FavoriteAssetBytes(
                    asset = FavoriteAsset(
                        id = id,
                        file = "assets/$id.$ext",
                        mime = mimeHint ?: mimeForExt(ext),
                        sha256 = sha,
                        size = bytes.size.toLong()
                    ),
                    bytes = bytes
                )
            }
            val token = assetToken(asset.asset.id)
            pathToToken[path] = token
            return token
        }

        val avatarToken = persona?.avatarPath?.takeIf(String::isNotBlank)?.let { register(it, null) }
        val roots = listOfNotNull(
            context.filesDir?.absolutePath,
            context.cacheDir?.absolutePath,
            context.noBackupFilesDir?.absolutePath
        ).filter { it.isNotBlank() }

        val messages = rawMessages
            .filter { it.role != "system" }
            .map { message -> snapshotMessage(message, { path, mime -> register(path, mime) }, pathToToken, roots, missing) }

        val assetsList = assets.values.map { it.asset }
        val snapshot = FavoriteSnapshot(
            conversation = FavoriteConversation(
                title = conversation.title,
                type = conversation.type,
                book = book,
                persona = FavoritePersona(
                    name = personaName,
                    avatarAsset = avatarToken,
                    appearanceJson = persona?.chatAppearance()?.let(PersonaChatAppearanceCodec::encode)
                ),
                bookScopes = favoriteScopes,
                createdAt = conversation.createdAt,
                updatedAt = conversation.updatedAt
            ),
            messages = messages,
            assets = assetsList,
            missingAssets = missing.toList()
        )
        val meta = FavoriteMeta(
            favoriteId = favoriteId,
            title = conversation.title,
            conversationType = conversation.type,
            book = book,
            personaName = personaName,
            createdAt = conversation.createdAt,
            updatedAt = conversation.updatedAt,
            sourceUpdatedAt = sourceUpdatedAt ?: conversation.updatedAt,
            messageCount = messages.count { it.role == "user" || it.role == "assistant" },
            assetCount = assetsList.size,
            source = source,
            complete = missing.isEmpty(),
            missing = missing.toList()
        )
        BuiltFavorite(meta = meta, snapshot = snapshot, assets = assets.values.toList())
    }

    private fun snapshotMessage(
        message: MessageEntity,
        register: (String, String?) -> String?,
        pathToToken: Map<String, String>,
        roots: List<String>,
        missing: MutableSet<String>
    ): FavoriteMessage {
        val attachments = MessageAttachment.decode(message.attachmentsJson).map { attachment ->
            val file = File(context.filesDir, attachment.path)
            val token = register(file.absolutePath, attachment.mime)
            FavoriteAttachment(
                type = attachment.type,
                asset = token.orEmpty(),
                mime = attachment.mime,
                name = attachment.name
            )
        }

        val fields = listOf(
            message.content,
            message.reasoningContent,
            message.toolCallsJson,
            message.uiStateJson,
            message.uiContextJson
        )
        fields.forEach { text ->
            if (!text.isNullOrEmpty()) {
                FavoriteCodec.findLocalPaths(text, roots).forEach { path ->
                    if (File(path).isFile) register(path, null)
                }
            }
        }
        fun rewrite(text: String?): String? =
            text?.let { FavoriteCodec.rewritePaths(it, pathToToken) }

        return FavoriteMessage(
            role = message.role,
            content = rewrite(message.content).orEmpty(),
            createdAt = message.createdAt,
            editedAt = message.editedAt,
            reasoningContent = rewrite(message.reasoningContent),
            toolCallsJson = rewrite(message.toolCallsJson),
            toolCallId = message.toolCallId,
            attachments = attachments,
            uiStateJson = rewrite(message.uiStateJson),
            uiContextJson = rewrite(message.uiContextJson),
            clientRoundId = message.clientRoundId,
            sourceBookIdsJson = message.sourceBookIdsJson,
            tokenUsage = message.tokenUsage,
            inputTokens = message.inputTokens,
            outputTokens = message.outputTokens,
            generationTimeMs = message.generationTimeMs,
            relatedRoundIdsJson = message.relatedRoundIdsJson,
            sourceScopeChapterIndex = message.sourceScopeChapterIndex,
            sourceScopeCharOffset = message.sourceScopeCharOffset
        )
    }

    private fun descriptorOf(book: BookEntity, sourceRevision: String? = null): BookDescriptor = BookDescriptor(
        bookKey = BookKeys.forTitle(book.title),
        title = book.title,
        author = book.author,
        sourceSha256 = book.sourceSha256,
        sourceRevision = sourceRevision,
        sourceType = book.sourceType.name,
        sourceByteSize = book.sourceByteSize
    )

    private fun mimeForExt(ext: String): String = when (ext) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "txt" -> "text/plain"
        "json" -> "application/json"
        else -> "application/octet-stream"
    }

    private companion object {
        const val MAX_ASSET_BYTES = 30L * 1024 * 1024
        const val ASSET_ID_LENGTH = 24
    }
}
