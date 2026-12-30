package com.mozhi.reader.core.datastore

/**
 * 伴读回复里的引用标记开关。
 *
 * 这些标记（〔原文 第N章〕「逐字引文」、〔书籍#ID 第N章〕「逐字引文」、〔来源 网址〕）
 * 都由模型输出，引文与网址会占用输出 token。默认关闭：不要求模型输出标记，
 * 历史消息里的标记仍照常解析与展示，重新打开即恢复。
 */
data class CompanionCitationSettings(
    /** 书中原文脚注：书内伴读与书库伴读共用。 */
    val quoteCitations: Boolean = false,
    /** 网页来源标注：仅书内伴读的联网工具使用。 */
    val webSourceCitations: Boolean = false
)
