package com.mozhi.reader.ai.prompt

import com.mozhi.reader.ai.agent.PromptAnnotation
import com.mozhi.reader.ai.agent.formatPromptAnnotations
import com.mozhi.reader.ai.client.AiClientFactory
import com.mozhi.reader.core.database.entity.ModelRole
import com.mozhi.reader.core.diag.trace.ApiTraceContext
import com.mozhi.reader.core.diag.trace.TracePurpose
import com.mozhi.reader.core.database.entity.PersonaEntity
import com.mozhi.reader.core.database.entity.exampleDialogs
import com.mozhi.reader.core.database.entity.worldBook
import com.mozhi.reader.core.datastore.ReaderSettingsRepository
import com.mozhi.reader.core.datastore.UserMask
import com.mozhi.reader.core.datastore.UserMaskStore
import com.mozhi.reader.core.library.AnnotationRepository
import com.mozhi.reader.core.library.LibraryRepository
import com.mozhi.reader.core.retrieval.ReadingScope
import com.mozhi.reader.core.vector.Embeddings
import com.mozhi.reader.core.vector.VectorQueries
import io.objectbox.BoxStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.first

/** 组装系统提示词用的书籍进度快照。 */
data class BookProgress(
    val title: String,
    val author: String,
    val totalChapters: Int,
    /** 0 起的当前章节索引。 */
    val currentChapterIndex: Int,
    val currentChapterTitle: String?,
    val previousChapterTitle: String? = null,
    val currentChapterProgressPercent: Int? = null
)

/**
 * 本轮对话的呈现形态，决定要不要告诉模型「输出会被逐行拆成气泡」以及「可以发语音」。
 *
 * 纪律：能力关着就**一个字都不写**。告诉模型可以发语音、结果应用不给合成，
 * 只会让它输出永远兑现不了的标记（与「工具关了就不注册」同一条）。
 */
data class ConversationShape(
    val multiBubble: Boolean = false,
    /** 语音开关已开 **且** 当前角色绑定了音色，两者缺一都是 false。 */
    val voiceEnabled: Boolean = false,
    /** 自主生图已开且本轮实际提供 generate_image；显式生图请求不等于自主授权。 */
    val imageEnabled: Boolean = false,
    /** 互动回答（生成式界面）本轮可用的能力；默认关，关着时提示词里一个字都不写。 */
    val genUi: com.mozhi.reader.ai.genui.GenUiCapabilities = com.mozhi.reader.ai.genui.GenUiCapabilities()
) {
    val active: Boolean get() = multiBubble || voiceEnabled || imageEnabled
}

/**
 * 伴读上下文构建器（DEVELOPMENT_PLAN §4.5）：每次请求前组装系统提示词——
 * 人设 → 书籍进度 → 防剧透边界 → 主动记忆 → 场景原文，
 * 按「字符数/2 ≈ token」做预算控制，超限先弃记忆、再截场景，人设与防剧透永不裁。
 *
 * 防剧透在这里只是「声明」层；硬过滤在 search_book 的查询层与 embedding 管线两端各有一道。
 */
@Singleton
class CompanionContextBuilder @Inject constructor(
    private val libraryRepository: LibraryRepository,
    private val annotationRepository: AnnotationRepository,
    private val clientFactory: dagger.Lazy<AiClientFactory>,
    private val vectorStore: dagger.Lazy<BoxStore>,
    private val userMaskStore: UserMaskStore,
    private val settingsRepository: ReaderSettingsRepository,
    private val prompts: SystemPromptResolver
) {
    /**
     * @param scene 调用方备好的场景原文（选段及其邻域，或章节开头），可空
     * @param memoryQuery 用于主动记忆检索的文本（通常是用户最新一条输入），可空
     */
    suspend fun build(
        persona: PersonaEntity?,
        bookId: Long?,
        scene: String? = null,
        memoryQuery: String? = null,
        readingScope: ReadingScope,
        conversationShape: ConversationShape = ConversationShape(),
        budgetChars: Int = DEFAULT_BUDGET_CHARS,
        conversationId: Long? = null
    ): String {
        val progress = progressFor(bookId)
        val promptAnnotations = if (bookId != null && progress != null) {
            formatPromptAnnotations(annotationRepository.getForChapter(bookId, progress.currentChapterIndex)
                .filter { com.mozhi.reader.core.retrieval.AnnotationVisibility.isVisible(it, readingScope) })
        } else {
            emptyList()
        }
        val userMask = userMaskStore.activeMask()
        val memorySettings = settingsRepository.companionMemorySettings.first()
        val citationSettings = settingsRepository.companionCitations.first()
        val memories = if (
            persona != null &&
            persona.memoryEnabled &&
            memorySettings.longTermEnabled &&
            !memoryQuery.isNullOrBlank()
        ) {
            retrieveMemories(
                personaId = persona.id,
                query = memoryQuery,
                // 关闭跨书记忆＝把召回收窄到当前书；跨书的全局记忆（bookId 为 null）
                // 同样不参与，这正是该开关的语义。
                bookId = bookId.takeUnless { memorySettings.crossBookEnabled },
                currentBookId = bookId,
                maskId = userMask?.id ?: 0L,
                readingScope = readingScope,
                conversationId = conversationId
            )
        } else {
            emptyList()
        }
        return assemble(
            persona = persona,
            userMask = userMask,
            progress = progress,
            scene = scene,
            annotations = promptAnnotations,
            memories = memories,
            // 用户画像是角色级全局数据，没有 bookId 来源。跨书关闭时不得把它注入
            // 书内会话，否则其中偶然混入的其他书信息会绕过记忆的 bookId 过滤。
            userProfile = persona
                ?.takeIf {
                    it.memoryEnabled && memorySettings.longTermEnabled &&
                        (bookId == null || memorySettings.crossBookEnabled)
                }
                ?.userProfile
                .orEmpty(),
            readingScope = readingScope,
            conversationShape = conversationShape,
            quoteCitations = citationSettings.quoteCitations,
            // 关键词触发的世界书条目拿「场景原文 + 用户最新输入」当命中材料。
            loreTrigger = listOfNotNull(scene, memoryQuery).joinToString("\n"),
            budgetChars = budgetChars,
            prompts = prompts.snapshot(COMPANION_PROMPT_IDS)
        )
    }

    /** 工具轮规划器的系统提示词（不含人设/回答/引用规则）。 */
    suspend fun buildToolPlannerPrompt(bookId: Long?, readingScope: ReadingScope): String =
        toolPlannerPrompt(progressFor(bookId), readingScope, prompts.snapshot(listOf("companion.toolPlanner", "companion.progress", "companion.coverage.partial", "companion.coverage.whole")))

    private suspend fun progressFor(bookId: Long?): BookProgress? = bookId?.let { id ->
        libraryRepository.getBook(id)?.let { book ->
            val current = libraryRepository.getChapter(id, book.lastReadChapterIndex)
            BookProgress(
                title = book.title,
                author = book.author,
                totalChapters = book.totalChapters,
                currentChapterIndex = book.lastReadChapterIndex,
                currentChapterTitle = current?.title,
                previousChapterTitle = book.lastReadChapterIndex.takeIf { it > 0 }
                    ?.let { libraryRepository.getChapterTitle(id, it - 1) },
                currentChapterProgressPercent = current?.charCount
                    ?.takeIf { it > 0 }
                    ?.let { total -> (book.lastReadCharOffset.coerceIn(0, total) * 100 / total) }
            )
        }
    }

    /** 记忆是增益项：embedding 未配置、检索失败一律静默降级为空。 */
    private suspend fun retrieveMemories(
        personaId: Long,
        query: String,
        bookId: Long?,
        currentBookId: Long?,
        maskId: Long,
        readingScope: ReadingScope,
        conversationId: Long?
    ): List<String> = try {
        val resolved = clientFactory.get().forRole(ModelRole.EMBEDDING)
        val trace = conversationId?.let {
            ApiTraceContext(it, TracePurpose.EMBEDDING, callSite = "CompanionContextBuilder")
        }
        val vector = Embeddings.conformToIndex(resolved.client.embed(listOf(query), trace).first())
        VectorQueries.searchMemories(
            vectorStore.get(),
            personaId,
            vector,
            MEMORY_TOP_K,
            bookId,
            maskId,
            currentBookId,
            readingScope.maxChapterIndex,
            readingScope.maxCharOffset
        ).map { it.get().summary }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptyList()
    }

    companion object {
        /** ≈ 8k token（按字符数/2 估算）。 */
        const val DEFAULT_BUDGET_CHARS = 16_000
        const val SCENE_MAX_CHARS = 2_000
        const val MEMORY_TOP_K = 5

        private const val MIN_SCENE_CHARS = 200

        internal val COMPANION_PROMPT_IDS = listOf(
            "companion.system",
            "companion.persona.default",
            "companion.persona.roleplay",
            "companion.persona.assistant",
            "companion.userProfile",
            "companion.userMask",
            "companion.progress",
            "companion.spoiler",
            "companion.coverage.partial",
            "companion.coverage.whole",
            "companion.conversationShape",
            "companion.memory",
            "companion.annotations",
            "companion.scene",
            "companion.toolPlanner"
        )

        /** 纯组装，便于单测。[loreTrigger] 是关键词触发条目的命中材料。 */
        fun assemble(
            persona: PersonaEntity?,
            userMask: UserMask? = null,
            progress: BookProgress?,
            scene: String?,
            memories: List<String>,
            annotations: List<PromptAnnotation> = emptyList(),
            userProfile: String = "",
            readingScope: ReadingScope,
            conversationShape: ConversationShape = ConversationShape(),
            loreTrigger: String = "",
            budgetChars: Int = DEFAULT_BUDGET_CHARS,
            quoteCitations: Boolean = true,
            prompts: PromptTemplates = PromptTemplates.DEFAULT
        ): String {
            val genUiBlock = com.mozhi.reader.ai.genui.GenUiPrompt.section(conversationShape.genUi).orEmpty()
            val fixedValues = mapOf<String, Any?>(
                "personaBlock" to personaBlock(persona, loreTrigger, prompts),
                // 画像与人设同级：它是「你认识的这个人是谁」，裁掉它角色立刻变得陌生。
                "userProfileBlock" to userProfileBlock(userProfile, prompts).orEmpty(),
                "userMaskBlock" to userMaskBlock(userMask, prompts).orEmpty(),
                "progressBlock" to progressBlock(progress, prompts).orEmpty(),
                "spoilerBlock" to spoilerBlock(progress, readingScope, prompts).orEmpty(),
                "coverageBlock" to coverageBlock(progress, readingScope, prompts).orEmpty(),
                // 形态说明和人设同属「怎么说话」，永不参与预算裁剪——
                // 裁掉它模型就会写回长段落，用户看到的是开关时灵时不灵。
                "conversationShapeBlock" to conversationShapeBlock(conversationShape, progress, prompts).orEmpty(),
                // 互动回答的规格同样不裁；预算按它的长度放宽，不挤掉记忆与场景原文。
                "genUiBlock" to genUiBlock,
                "hasProgress" to (progress != null),
                "quoteCitations" to quoteCitations
            )
            val budgetChars = budgetChars + genUiBlock.length
            var memoryBlock = memoryBlock(memories, prompts)
            var annotationBlock = annotationBlock(annotations, prompts)
            var sceneBlock = sceneBlock(scene, SCENE_MAX_CHARS, prompts)

            fun render(): String = prompts.render(
                "companion.system",
                fixedValues + mapOf(
                    "memoryBlock" to memoryBlock.orEmpty(),
                    "annotationBlock" to annotationBlock.orEmpty(),
                    "sceneBlock" to sceneBlock.orEmpty()
                )
            )

            if (render().length > budgetChars) memoryBlock = null
            if (render().length > budgetChars) annotationBlock = null
            if (render().length > budgetChars && sceneBlock != null) {
                val baseLength = prompts.render(
                    "companion.system",
                    fixedValues + mapOf("memoryBlock" to "", "annotationBlock" to "", "sceneBlock" to "")
                ).length
                val roomForScene = budgetChars - baseLength - sceneHeaderLength(prompts)
                sceneBlock = if (roomForScene > MIN_SCENE_CHARS) {
                    sceneBlock(scene, roomForScene, prompts)
                } else {
                    null
                }
            }
            return render()
        }

        /**
         * 工具轮规划器提示词：只含规划指令、书籍进度与可检索范围，不含人设、记忆、
         * 回答规则与引用规则，让便宜的工具模型只决定调用哪些工具，而不是写面向用户的回答。
         */
        fun toolPlannerPrompt(
            progress: BookProgress?,
            readingScope: ReadingScope,
            prompts: PromptTemplates = PromptTemplates.DEFAULT
        ): String = prompts.render(
            "companion.toolPlanner",
            mapOf(
                "progressBlock" to progressBlock(progress, prompts).orEmpty(),
                "coverageBlock" to coverageBlock(progress, readingScope, prompts).orEmpty()
            )
        )

        /**
         * 角色身份块：人设、说话风格、示例对话与命中的设定集。聊天、随读段评与其他要「以这个
         * 角色的口吻开口」的路径都从这里取，保证同一个角色在不同入口说话是同一个人。
         */
        internal fun personaBlock(
            persona: PersonaEntity?,
            loreTrigger: String,
            prompts: PromptTemplates = PromptTemplates.DEFAULT
        ): String {
            if (persona == null) return prompts.render("companion.persona.default")
            val dialogs = persona.exampleDialogs()
            val exampleDialogsBlock = if (dialogs.isEmpty()) "" else buildString {
                append("\n【示例对话】")
                dialogs.forEach { dialog ->
                    append("\n用户：").append(dialog.user)
                    append("\n").append(persona.name).append("：").append(dialog.assistant)
                }
            }
            // 世界书：总开关 → 条目开关 → 注入方式（常驻直接进；触发式要命中材料）。
            val lore = if (persona.worldBookEnabled) {
                persona.worldBook().filter { entry ->
                    entry.enabled && entry.content.isNotBlank() && (
                        entry.constant || entry.keys.any { key ->
                            key.isNotBlank() && loreTrigger.contains(key, ignoreCase = true)
                        }
                        )
                }
            } else {
                emptyList()
            }
            val worldBookBlock = if (lore.isEmpty()) "" else buildString {
                append("\n【设定集】")
                lore.forEach { entry ->
                    append("\n- ")
                    if (entry.name.isNotBlank()) append(entry.name).append("：")
                    append(entry.content)
                }
            }
            val id = if (persona.isRoleplay) "companion.persona.roleplay" else "companion.persona.assistant"
            return prompts.render(
                id,
                mapOf(
                    "name" to persona.name,
                    "personality" to persona.personality,
                    "speakingStyle" to persona.speakingStyle,
                    "exampleDialogsBlock" to exampleDialogsBlock,
                    "worldBookBlock" to worldBookBlock
                )
            )
        }

        private fun userProfileBlock(userProfile: String, prompts: PromptTemplates): String? = userProfile
            .trim()
            .takeIf(String::isNotEmpty)
            ?.let { prompts.render("companion.userProfile", mapOf("profile" to it)) }

        private fun userMaskBlock(mask: UserMask?, prompts: PromptTemplates): String? = mask?.let {
            prompts.render(
                "companion.userMask",
                mapOf("name" to it.name, "description" to it.description)
            )
        }

        private fun progressBlock(progress: BookProgress?, prompts: PromptTemplates): String? = progress?.let {
            prompts.render(
                "companion.progress",
                mapOf(
                    "title" to it.title,
                    "author" to it.author,
                    "totalChapters" to it.totalChapters,
                    "currentChapterNumber" to it.currentChapterIndex + 1,
                    "currentChapterTitle" to it.currentChapterTitle.orEmpty(),
                    "currentChapterPercent" to it.currentChapterProgressPercent,
                    "previousChapterTitle" to it.previousChapterTitle.orEmpty()
                )
            )
        }

        private fun spoilerBlock(
            progress: BookProgress?,
            readingScope: ReadingScope,
            prompts: PromptTemplates
        ): String? = progress?.takeUnless { readingScope.isWholeBook }?.let {
            prompts.render(
                "companion.spoiler",
                mapOf(
                    "maxChapterNumber" to readingScope.maxChapterIndex + 1,
                    "maxCharOffset" to readingScope.maxCharOffset
                )
            )
        }

        /**
         * 把「工具实际能访问的范围」直接写进提示词，省得模型为了确认范围先调用
         * get_reading_progress，或给 grep_book 显式填一遍默认的 from/to。
         */
        private fun coverageBlock(
            progress: BookProgress?,
            readingScope: ReadingScope,
            prompts: PromptTemplates
        ): String? {
            if (progress == null || progress.totalChapters <= 0) return null
            return if (readingScope.isWholeBook) {
                prompts.render("companion.coverage.whole", mapOf("totalChapters" to progress.totalChapters))
            } else {
                val last = readingScope.clampLastChapter(progress.totalChapters) + 1
                val limit = readingScope.maxCharOffset
                val charNote = if (limit == Int.MAX_VALUE) "" else "（第 $last 章仅前 $limit 字符，超出会被强制截断）"
                prompts.render(
                    "companion.coverage.partial",
                    mapOf("lastChapter" to last, "charNote" to charNote)
                )
            }
        }

        /**
         * 输出形态说明。两项能力各自独立成句：只开语音时不该逼模型分行，
         * 只开多气泡时也不该让它以为可以发语音。
         */
        private fun conversationShapeBlock(
            shape: ConversationShape,
            progress: BookProgress?,
            prompts: PromptTemplates
        ): String? {
            if (!shape.active) return null
            return prompts.render(
                "companion.conversationShape",
                mapOf(
                    "bookTitle" to progress?.title.orEmpty(),
                    "multiBubble" to shape.multiBubble,
                    "voiceEnabled" to shape.voiceEnabled,
                    "imageEnabled" to shape.imageEnabled
                )
            )
        }

        private fun memoryBlock(memories: List<String>, prompts: PromptTemplates): String? =
            memories.takeIf { it.isNotEmpty() }?.let { list ->
                prompts.render("companion.memory", mapOf("memories" to list.joinToString("\n") { "- $it" }))
            }

        private fun annotationBlock(annotations: List<PromptAnnotation>, prompts: PromptTemplates): String? =
            annotations.takeIf { it.isNotEmpty() }?.let { rows ->
                val body = rows.joinToString("\n") { row ->
                    buildString {
                        append("- 「").append(row.quote).append("」")
                        if (row.note.isNotBlank()) append("（想法：").append(row.note).append("）")
                    }
                }
                prompts.render("companion.annotations", mapOf("annotations" to body))
            }

        private fun sceneHeaderLength(prompts: PromptTemplates): Int =
            (prompts.render("companion.scene", mapOf("scene" to "x")).length - 1).coerceAtLeast(0)

        private fun sceneBlock(scene: String?, maxChars: Int, prompts: PromptTemplates): String? =
            scene?.trim()?.takeIf(String::isNotEmpty)?.let { text ->
                prompts.render("companion.scene", mapOf("scene" to text.take(maxChars)))
            }
    }
}
