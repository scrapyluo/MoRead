package com.mozhi.reader.core.diag.trace

/** 会话追踪只覆盖伴读；翻译、提问、解析等 SELECTION/CHAT 会话不记录。 */
object TracePolicy {
    const val COMPANION_TYPE = "COMPANION"
    const val LIBRARY_COMPANION_TYPE = "LIBRARY_COMPANION"

    fun isCompanionType(type: String?): Boolean =
        type == COMPANION_TYPE || type == LIBRARY_COMPANION_TYPE
}
