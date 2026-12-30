package com.mozhi.reader.core.retrieval

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64

/**
 * Stateless, self-contained pagination cursor for grep_book.
 *
 * The cursor binds the query configuration and the snapshot of scanned content, and carries only
 * the next match offset as mutable state. Every binding is validated again on use, so a cursor
 * survives process restarts and registry eviction while still being rejected when the book
 * revision, reading scope, pattern or scan coverage changes. A tampered cursor can at most select
 * another page of the same query: the tool is read-only and the pattern always comes from the
 * current request.
 */
object GrepCursor {
    const val PREFIX = "g2."
    private const val VERSION: Byte = 2
    private const val HASH_BYTES = 16
    private const val HEX_CHARS = HASH_BYTES * 2
    private const val PAYLOAD_BYTES = 80
    private const val MAX_CURSOR_CHARS = 512
    private const val NO_CHAPTER = -1

    data class Page(
        val bookId: Long,
        val revisionHash: String,
        val scope: ReadingScope,
        val patternHash: String,
        val normalize: Boolean,
        val contextChars: Int,
        val skip: Int,
        val coverageSignatureHash: String,
        val firstChapterIndex: Int = 0,
        val requestedToChapter: Int? = null
    )

    /** Binds the normalization version so an app upgrade cannot reuse an offset from an old scan. */
    fun patternHash(pattern: String): String {
        val version = BookGrep.NORMALIZATION_VERSION
        val buffer = ByteBuffer.allocate((version.length + 1 + pattern.length) * 2).order(ByteOrder.BIG_ENDIAN)
        version.forEach { buffer.putChar(it) }
        buffer.putChar('\u0000')
        pattern.forEach { buffer.putChar(it) }
        return hash16(buffer.array())
    }

    fun revisionHash(revision: String): String = hash16(revision.toByteArray(Charsets.UTF_8))

    fun coverageSignatureHash(signature: String): String = hash16(signature.toByteArray(Charsets.UTF_8))

    fun encode(page: Page): String {
        require(page.patternHash.length == HEX_CHARS &&
            page.revisionHash.length == HEX_CHARS &&
            page.coverageSignatureHash.length == HEX_CHARS) { "游标哈希长度无效" }
        require(page.skip >= 0 && page.skip <= Int.MAX_VALUE - GrepOptions.MAX_SAMPLES) { "游标偏移无效" }
        require(page.contextChars in 0..GrepOptions.MAX_CONTEXT_CHARS) { "游标上下文长度无效" }
        require(page.firstChapterIndex in 0..page.scope.maxChapterIndex) { "游标章节范围无效" }
        require(page.requestedToChapter == null || page.requestedToChapter > 0) { "游标章节范围无效" }
        val buffer = ByteBuffer.allocate(PAYLOAD_BYTES).order(ByteOrder.BIG_ENDIAN)
        buffer.put(VERSION)
        buffer.putLong(page.bookId)
        buffer.putInt(page.firstChapterIndex)
        buffer.putInt(page.requestedToChapter ?: NO_CHAPTER)
        buffer.putInt(page.skip)
        buffer.put(if (page.normalize) 1 else 0)
        buffer.putShort(page.contextChars.toShort())
        buffer.putInt(page.scope.maxChapterIndex)
        buffer.putInt(page.scope.maxCharOffset)
        buffer.put(hexToBytes(page.patternHash))
        buffer.put(hexToBytes(page.revisionHash))
        buffer.put(hexToBytes(page.coverageSignatureHash))
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(buffer.array())
    }

    /** Returns null for any malformed, truncated, tampered or unknown-version cursor. */
    fun decode(cursor: String): Page? {
        if (!cursor.startsWith(PREFIX) || cursor.length > MAX_CURSOR_CHARS) return null
        val payload = cursor.substring(PREFIX.length)
        if (payload.isEmpty()) return null
        val bytes = try {
            Base64.getUrlDecoder().decode(payload)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.size != PAYLOAD_BYTES || bytes[0] != VERSION) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buffer.get()
        val bookId = buffer.long
        val firstChapter = buffer.int
        val requestedToChapter = buffer.int
        val skip = buffer.int
        val normalizeByte = buffer.get().toInt()
        val contextChars = buffer.short.toInt()
        val scopeChapter = buffer.int
        val scopeOffset = buffer.int
        val patternHash = readHex(buffer)
        val revisionHash = readHex(buffer)
        val coverageHash = readHex(buffer)
        if (normalizeByte != 0 && normalizeByte != 1) return null
        if (contextChars !in 0..GrepOptions.MAX_CONTEXT_CHARS) return null
        if (skip < 0 || skip > Int.MAX_VALUE - GrepOptions.MAX_SAMPLES) return null
        if (scopeChapter < 0 || scopeOffset < 0) return null
        if (firstChapter < 0 || firstChapter > scopeChapter) return null
        if (requestedToChapter != NO_CHAPTER && requestedToChapter <= 0) return null
        return Page(
            bookId = bookId,
            revisionHash = revisionHash,
            scope = ReadingScope.upto(scopeChapter, scopeOffset),
            patternHash = patternHash,
            normalize = normalizeByte == 1,
            contextChars = contextChars,
            skip = skip,
            coverageSignatureHash = coverageHash,
            firstChapterIndex = firstChapter,
            requestedToChapter = requestedToChapter.takeIf { it != NO_CHAPTER }
        )
    }

    private fun hash16(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(HEX_CHARS) {
            for (i in 0 until HASH_BYTES) append("%02x".format(digest[i]))
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length == HEX_CHARS) { "游标哈希长度无效" }
        return ByteArray(HASH_BYTES) { index ->
            hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    private fun readHex(buffer: ByteBuffer): String {
        val bytes = ByteArray(HASH_BYTES)
        buffer.get(bytes)
        return buildString(HEX_CHARS) {
            for (b in bytes) append("%02x".format(b))
        }
    }
}
