package com.mozhi.reader.ai.prompt

import com.mozhi.reader.core.datastore.SystemPromptStore
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一次请求使用的提示词模板快照。纯函数构造器（选区、回顾、段评等）接收它，
 * 测试默认用 [DEFAULT]，不依赖 DataStore。
 */
class PromptTemplates(
    private val templates: Map<String, String> = emptyMap()
) {
    fun template(id: String): String = templates[id] ?: SystemPromptCatalog.require(id).template

    fun render(id: String, values: Map<String, Any?> = emptyMap()): String {
        val spec = SystemPromptCatalog.require(id)
        val content = spec.readOnlyContent?.invoke() ?: template(id)
        val rendered = PromptTemplate.render(content, values)
        return if (spec.fixedSuffix.isNotBlank()) (rendered + spec.fixedSuffix).trim() else rendered
    }

    /** 只读查看器的内容；可编辑条目返回生效模板。 */
    fun content(id: String): String {
        val spec = SystemPromptCatalog.require(id)
        return spec.readOnlyContent?.invoke() ?: template(id)
    }

    companion object {
        val DEFAULT = PromptTemplates()
    }
}

@Singleton
class SystemPromptResolver private constructor(
    private val loadOverrides: suspend () -> Map<String, String>,
    val overrides: kotlinx.coroutines.flow.Flow<Map<String, String>>
) {
    @Inject constructor(store: SystemPromptStore) : this({ store.current() }, store.overrides)

    suspend fun snapshot(ids: Collection<String> = SystemPromptCatalog.all.map { it.id }): PromptTemplates {
        val current = loadOverrides()
        return PromptTemplates(ids.associateWith { id -> resolveTemplate(id, current[id]) })
    }

    suspend fun render(id: String, values: Map<String, Any?> = emptyMap()): String =
        snapshot(listOf(id)).render(id, values)

    suspend fun content(id: String): String = snapshot(listOf(id)).content(id)

    /** 生效模板（含覆盖值）的稳定哈希，用于缓存失效与调度策略身份。 */
    suspend fun revision(id: String): String = revision(listOf(id))

    suspend fun revision(ids: Collection<String>): String {
        val snapshot = snapshot(ids)
        val digest = MessageDigest.getInstance("SHA-256")
        ids.sorted().forEach { id ->
            val spec = SystemPromptCatalog.require(id)
            val text = spec.readOnlyContent?.invoke() ?: snapshot.template(id) + "\n" + spec.fixedSuffix
            digest.update(id.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(text.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 覆盖值只有在语法合法、变量都认识、必填变量仍在时才生效；否则回落默认模板，
     * 保证旧版本保存的内容或未来目录调整不会让请求崩掉。
     */
    fun resolveTemplate(id: String, override: String?): String {
        val spec = SystemPromptCatalog.require(id)
        if (spec.kind == PromptKind.READ_ONLY) return spec.previewContent()
        val candidate = override?.trim().orEmpty()
        if (candidate.isEmpty()) return spec.template
        return if (PromptTemplate.validate(candidate, spec).isEmpty()) candidate else spec.template
    }

    companion object {
        /** 测试/默认构造用：不读 DataStore，所有提示词使用目录默认值。 */
        val DEFAULT = SystemPromptResolver({ emptyMap() }, kotlinx.coroutines.flow.flowOf(emptyMap()))
    }
}
