package com.mozhi.reader.core.diag.trace

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * 让工具内部（重排/嵌入）也能拿到当前会话/回合上下文。聊天请求本身通过 ChatOptions.trace
 * 显式传递；这个协程元素只用于无法直接传参的嵌套调用。
 */
class ApiTraceElement(val context: ApiTraceContext) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ApiTraceElement>
}

suspend fun currentApiTrace(): ApiTraceContext? =
    currentCoroutineContext()[ApiTraceElement]?.context

suspend fun <T> withApiTrace(context: ApiTraceContext, block: suspend () -> T): T =
    withContext(ApiTraceElement(context)) { block() }
