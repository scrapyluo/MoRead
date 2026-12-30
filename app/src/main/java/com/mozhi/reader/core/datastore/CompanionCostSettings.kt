package com.mozhi.reader.core.datastore

/**
 * 伴读单次提问的成本控制。
 *
 * 这些设置只限制工具轮次和输入上下文，不限制模型输出的 `max_tokens`；
 * 达到轮数或 token 预算时，最后一轮不带工具，让模型基于已有资料完整作答。
 */
data class CompanionCostSettings(
    /** 一次提问最多允许的工具调用轮数（1-8）。 */
    val maxToolRounds: Int = DEFAULT_MAX_TOOL_ROUNDS,
    /** 单次提问累计输入+输出 token 预算；0 = 不限。 */
    val tokenBudget: Int = 0,
    /** 是否折叠更早提问（倒数第二次 USER 之前）的工具结果；当前和上一次提问保持完整。 */
    val foldOldToolResults: Boolean = true,
    /**
     * 主模型回答轮是否保留工具兜底。开启时工具模型漏检索主模型还能补查（回答轮多带工具定义）；
     * 关闭时主模型只基于已有资料回答。仅在分配了与主模型不同的「伴读工具」模型时有区别。
     */
    val keepToolsOnAnswerRound: Boolean = true
) {
    val effectiveMaxToolRounds: Int get() = maxToolRounds.coerceIn(1, MAX_TOOL_ROUNDS)
    val effectiveTokenBudget: Int get() = tokenBudget.coerceAtLeast(0)

    companion object {
        const val DEFAULT_MAX_TOOL_ROUNDS = 8
        const val MAX_TOOL_ROUNDS = 8
    }
}
