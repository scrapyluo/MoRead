package com.mozhi.reader.ai.agent

import com.mozhi.reader.ai.client.ToolSpec
import com.mozhi.reader.core.diag.trace.ApiTraceContext
import com.mozhi.reader.core.diag.trace.withApiTrace
import kotlinx.serialization.json.JsonObject

/**
 * A local capability the agent can invoke. [spec] is what the model sees; [displayName] is the
 * user-facing status line ("正在查询阅读进度"); [execute] runs on the caller's dispatcher and
 * returns an explicit outcome with a separate payload for the model.
 */
interface AgentTool {
    val spec: ToolSpec
    val displayName: String

    /** true = 只读、无副作用，可与同一轮的其他只读调用并发执行（见 [ParallelToolRunner]）。 */
    val concurrencySafe: Boolean get() = spec.name in ConcurrencySafeTools.NAMES

    suspend fun execute(arguments: JsonObject): ToolResult

    /**
     * 带会话追踪的执行入口。默认实现只在执行期间安装协程上下文；工具内部可以继续
     * withContext(Dispatchers.IO/Default)，元素会随协程传播。不产生 AgentEvent，所以不会破坏 flow。
     */
    suspend fun execute(arguments: JsonObject, trace: ApiTraceContext?): ToolResult =
        if (trace == null) execute(arguments) else withApiTrace(trace) { execute(arguments) }
}
