package com.mozhi.reader.core.cloud

import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * 云端数据里对一本书的共享描述。收藏快照和未来的云端书籍（books/<bookKey>/book.json）共用，
 * 不依赖本机 Room 的自增 bookId。
 *
 * [bookKey] 是目录分组用的稳定键；上云后应固定保存，改名不移动目录。
 * 强标识（[sourceSha256] / [sourceRevision]）用于跨设备匹配同一本书。
 */
@Serializable
data class BookDescriptor(
    val bookKey: String,
    val title: String,
    val author: String = "",
    val sourceSha256: String? = null,
    val sourceRevision: String? = null,
    val sourceType: String? = null,
    val sourceByteSize: Long? = null,
    val coverAsset: String? = null
)

object BookKeys {
    /** 与 tools/favorites/import_official_exports.py 保持同一规则。 */
    fun forTitle(title: String): String {
        val normalized = normalizeTitle(title)
        val slug = normalized
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), "-")
            .trim('-')
            .take(48)
            .ifBlank { "book" }
        val hash = sha256Hex(normalized).take(8)
        return "$slug-$hash"
    }

    fun normalizeTitle(title: String): String =
        title.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
