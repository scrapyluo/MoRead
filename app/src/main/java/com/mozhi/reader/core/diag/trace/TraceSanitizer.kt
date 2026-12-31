package com.mozhi.reader.core.diag.trace

import com.mozhi.reader.core.diag.redactSensitiveQuery

/** 打包/落盘前清洗疑似密钥；只替换值，不改变字段名和普通正文。 */
object TraceSanitizer {
    data class Sanitized(val text: String, val redactions: Int)

    private val sensitiveField = Regex(
        """(?i)("(?:api[_-]?key|apikey|authorization|x-api-key|x-goog-api-key|access[_-]?token|refresh[_-]?token|secret|password|client[_-]?secret)"\s*:\s*")([^"\\]*(?:\\.[^"\\]*)*)(")"""
    )

    private val tokenPatterns = listOf(
        Regex("""sk-ant-[A-Za-z0-9_-]{20,}"""),
        Regex("""sk-[A-Za-z0-9_-]{20,}"""),
        Regex("""ghp_[A-Za-z0-9]{20,}"""),
        Regex("""github_pat_[A-Za-z0-9_]{20,}"""),
        Regex("""AIza[0-9A-Za-z_-]{20,}"""),
        Regex("""xox[baprs]-[A-Za-z0-9-]{16,}"""),
        Regex("""(?i)Bearer\s+[A-Za-z0-9._~+/=-]{16,}""")
    )

    fun sanitize(input: String): Sanitized {
        var text = input
        var count = 0
        text = sensitiveField.replace(text) { match ->
            count++
            "${match.groupValues[1]}[REDACTED]${match.groupValues[3]}"
        }
        tokenPatterns.forEach { pattern ->
            val matches = pattern.findAll(text).count()
            if (matches > 0) {
                count += matches
                text = pattern.replace(text, "[REDACTED]")
            }
        }
        return Sanitized(text, count)
    }

    /** 清洗后仍命中高置信度 token 模式才阻断上传；正常正文里的 "token" 不会误判。 */
    fun hasHighConfidenceSecret(input: String): Boolean =
        tokenPatterns.any { it.containsMatchIn(input) }

    fun sanitizeUrl(url: String): String = redactSensitiveQuery(url)
}
