package com.mozhi.reader.ai.agent

import com.mozhi.reader.ai.client.ChatMessage
import com.mozhi.reader.ai.client.ChatRole
import com.mozhi.reader.ai.persona.PersonaRepository
import com.mozhi.reader.core.database.entity.AnnotationEntity
import com.mozhi.reader.core.database.entity.AnnotationReplyEntity
import com.mozhi.reader.core.database.entity.BookEntity
import com.mozhi.reader.core.database.entity.PersonaEntity
import com.mozhi.reader.core.library.AnnotationRepository
import com.mozhi.reader.core.library.LibraryRepository
import com.mozhi.reader.core.retrieval.ReadingScope
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first

/**
 * 段评讨论串的 AI 应答：以角色身份对一条批注的讨论作答。
 *
 * 走 [AgentLoop.runDetached]——讨论内容归 annotation_replies，绝不落聊天会话
 * （否则污染统计口径与记忆固化）。工具白名单只留检索类；上下文 = 人设 +
 * 锚点原文邻域 + 完整讨论串，防剧透照旧（邻域截到用户当前阅读位置）。
 */
@Singleton
class AnnotationDiscussionService @Inject constructor(
    private val agentLoop: AgentLoop,
    private val toolset: ReaderToolset,
    private val libraryRepository: LibraryRepository,
    private val annotationRepository: AnnotationRepository,
    private val personaRepository: PersonaRepository,
    private val settingsRepository: com.mozhi.reader.core.datastore.ReaderSettingsRepository,
    private val userMaskStore: com.mozhi.reader.core.datastore.UserMaskStore,
    private val promptResolver: com.mozhi.reader.ai.prompt.SystemPromptResolver
) {
    sealed interface Event {
        data class Text(val delta: String) : Event
        data class ToolActivity(val label: String) : Event
        data class Done(val replyId: Long) : Event
        data class Failed(val message: String) : Event
    }

    /**
     * 让 [personaId] 回复 [annotationId] 的讨论串（最新一条用户发言视为被回复对象）。
     * 完成时把全文写入 annotation_replies 并发出 [Event.Done]。
     *
     * [roundtable]＝读者点了「大家聊聊」：几个角色轮流各说一句。每个人开口前都重新读一遍讨论串，
     * 所以看得到前一位刚说的话；提示词要求接着别人的话说、不重复、更短。
     */
    fun respond(bookId: Long, annotationId: Long, personaId: Long, roundtable: Boolean = false): Flow<Event> = flow {
        try {
            val persona = personaRepository.getPersona(personaId)
                ?: run { emit(Event.Failed("角色不存在或已删除")); return@flow }
            val annotation = annotationRepository.getAnnotation(annotationId)
                ?: run { emit(Event.Failed("这条批注已被删除")); return@flow }
            val book = libraryRepository.getBook(bookId)
                ?: run { emit(Event.Failed("书籍不存在")); return@flow }
            val scope = com.mozhi.reader.core.retrieval.ReadingScopeResolver.resolve(
                settingsRepository.companionSpoilerProtectionEnabled.first(), book)
            if (annotation.bookId != bookId) {
                emit(Event.Failed("这条批注不属于当前书籍")); return@flow
            }
            val replies = annotationRepository.getReplies(annotationId)
            val personaNames = personaRepository.getPersonas().associate { it.id to it.name }
            val neighborhood = loadAnchorNeighborhood(book, annotation, scope)
            val transcript = buildDiscussionTranscript(annotation, replies, personaNames)
            val promptSnapshot = promptResolver.snapshot(listOf("companion.discussion", "companion.discussionRequest"))
            val system = buildDiscussionSystemPrompt(
                persona = persona,
                book = book,
                chapterTitle = libraryRepository.getChapterTitle(bookId, annotation.chapterIndex),
                chapterNumber = annotation.chapterIndex + 1,
                quote = annotation.selectedText,
                neighborhood = neighborhood,
                transcript = transcript,
                readingScope = scope,
                roundtable = roundtable,
                prompts = promptSnapshot
            )
            val latestUser = replies.lastOrNull { it.personaId == null }?.contentMarkdown
                ?: annotation.note.takeIf { annotation.personaId == null && it.isNotBlank() }
            val memorySettings = settingsRepository.companionMemorySettings.first()
            val memoryEnabled = persona.memoryEnabled && memorySettings.longTermEnabled
            val enabledTools = CompanionToolRouter.forDiscussion(memoryEnabled)
            val tools = toolset.forBook(
                bookId = bookId,
                personaId = personaId,
                enabledTools = enabledTools,
                readingScope = scope,
                memoryScope = MemoryScope(
                    longTermEnabled = memoryEnabled,
                    crossBookChatSearch = memorySettings.crossBookChatSearchEnabled,
                    maskId = userMaskStore.activeMask()?.id ?: 0L
                )
            )
            val history = listOf(
                ChatMessage(ChatRole.SYSTEM, system),
                ChatMessage(
                    ChatRole.USER,
                    discussionRequest(persona.name, latestUser, roundtable,
                        othersSpoke = replies.any { it.personaId != null && it.personaId != personaId } ||
                            (annotation.personaId != null && annotation.personaId != personaId && annotation.note.isNotBlank()),
                        prompts = promptSnapshot)
                )
            )
            val text = StringBuilder()
            agentLoop.runDetached(history, tools, maxRounds = 5).collect { event ->
                when (event) {
                    is AgentEvent.Text -> {
                        text.append(event.text)
                        emit(Event.Text(event.text))
                    }
                    is AgentEvent.RoundStarted -> Unit
                    is AgentEvent.RoundCommitted -> Unit
                    // 讨论串是段落里的一条短发言，不该被一大段思维链压住。
                    is AgentEvent.Reasoning -> Unit
                    is AgentEvent.ToolRun -> emit(Event.ToolActivity(event.displayName))
                    is AgentEvent.ToolFinished -> Unit
                }
            }
            val content = text.toString().trim()
            if (content.isEmpty()) {
                emit(Event.Failed("角色没有说出话来，请重试"))
                return@flow
            }
            libraryRepository.getBook(bookId) ?: return@flow
            val currentAnnotation = annotationRepository.getAnnotation(annotationId) ?: return@flow
            if (currentAnnotation.bookId != bookId) return@flow
            val replyId = annotationRepository.addReply(
                annotationId = annotationId,
                personaId = personaId,
                contentMarkdown = content.take(MAX_REPLY_CHARS)
            )
            emit(Event.Done(replyId))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            emit(Event.Failed(error.message ?: "生成失败，请重试"))
        }
    }

    /** 锚点原文邻域：前后各 ~[NEIGHBORHOOD_RADIUS] 字；当前章截到用户实际阅读位置。 */
    private suspend fun loadAnchorNeighborhood(
        book: BookEntity,
        annotation: AnnotationEntity,
        scope: ReadingScope
    ): String {
        val chapter = libraryRepository.getChapters(book.id)
            .firstOrNull { it.chapterIndex == annotation.chapterIndex }
            ?: return annotation.selectedText
        val body = libraryRepository.readChapterText(book.id, chapter)
        val readLimit = scope.readableEnd(annotation.chapterIndex, body)
        return extractAnchorNeighborhood(
            chapterText = body,
            start = annotation.startCharOffset,
            end = annotation.endCharOffset,
            readLimit = readLimit,
            radius = NEIGHBORHOOD_RADIUS
        )
    }

    private companion object {
        const val NEIGHBORHOOD_RADIUS = 500
        const val MAX_REPLY_CHARS = 5_000
    }
}

/** 这一次发言的请求语。「大家聊聊」时让角色接着别人的话说，而不是各自对着原文再点评一遍。 */
internal fun discussionRequest(
    personaName: String,
    latestUser: String?,
    roundtable: Boolean,
    othersSpoke: Boolean,
    prompts: com.mozhi.reader.ai.prompt.PromptTemplates = com.mozhi.reader.ai.prompt.PromptTemplates.DEFAULT
): String = prompts.render(
    "companion.discussionRequest",
    mapOf(
        "roundtable" to roundtable,
        "latestUser" to latestUser,
        "othersClause" to (roundtable && othersSpoke),
        "personaName" to personaName
    )
)

/** 锚点邻域抽取；[readLimit] 非空时整段截到该 UTF-16 偏移（防剧透当前章后半）。 */
internal fun extractAnchorNeighborhood(
    chapterText: String,
    start: Int,
    end: Int,
    readLimit: Int?,
    radius: Int
): String {
    if (chapterText.isEmpty()) return ""
    val limit = (readLimit ?: chapterText.length).coerceIn(0, chapterText.length)
    val safeStart = start.coerceIn(0, limit)
    val safeEnd = end.coerceIn(safeStart, limit)
    val from = (safeStart - radius).coerceAtLeast(0)
    val to = (safeEnd + radius).coerceAtMost(limit)
    if (from >= to) return ""
    return buildString {
        if (from > 0) append("……")
        append(chapterText, from, to)
        if (to < limit) append("……")
    }
}

/** 讨论串转写成给模型看的对话记录；楼主层在最前。 */
internal fun buildDiscussionTranscript(
    annotation: AnnotationEntity,
    replies: List<AnnotationReplyEntity>,
    personaNames: Map<Long, String>
): String = buildString {
    val opener = annotation.personaId?.let { personaNames[it] ?: "已删除角色" } ?: "用户"
    append(opener).append("：")
    append(annotation.note.ifBlank { "（只划了这段原文，没有写想法）" })
    replies.forEach { reply ->
        val speaker = reply.personaId?.let { personaNames[it] ?: "已删除角色" } ?: "用户"
        append('\n').append(speaker).append("：").append(reply.contentMarkdown)
    }
}

internal fun buildDiscussionSystemPrompt(
    persona: PersonaEntity,
    book: BookEntity,
    chapterTitle: String?,
    chapterNumber: Int,
    quote: String,
    neighborhood: String,
    transcript: String,
    readingScope: ReadingScope,
    roundtable: Boolean = false,
    prompts: com.mozhi.reader.ai.prompt.PromptTemplates = com.mozhi.reader.ai.prompt.PromptTemplates.DEFAULT
): String = prompts.render(
    "companion.discussion",
    mapOf(
        "name" to persona.name,
        "personality" to persona.personality.trim(),
        "speakingStyle" to persona.speakingStyle.trim(),
        "bookTitle" to book.title,
        "wholeBook" to readingScope.isWholeBook,
        "maxChapterNumber" to readingScope.maxChapterIndex + 1,
        "chapterNumber" to chapterNumber,
        "chapterTitle" to chapterTitle.orEmpty(),
        "quote" to quote.take(600),
        "neighborhood" to neighborhood,
        "transcript" to transcript,
        "roundtable" to roundtable,
        "showAssistantRule" to !persona.isRoleplay
    )
)
