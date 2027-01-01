package com.mozhi.reader.ai.prompt

/**
 * 系统提示词模板：只支持变量插值与条件块，保持语法足够小、可校验、可预测。
 *
 * - `{{name}}`：插入变量；值为 null 或空串时为空。
 * - `{{#if name}}...{{else}}...{{/if}}`：条件成立时保留前一段，否则保留 else 段。
 *   条件对 Boolean 取自身，对字符串取非空白，其余非 null 值视为真。
 * - 连续三个及以上换行会合并成一个空行，避免空动态块留下多余空行。
 */
object PromptTemplate {
    const val MAX_TEMPLATE_CHARS = 20_000

    data class ValidationError(val message: String, val variable: String? = null)

    private sealed interface Node {
        data class Text(val value: String) : Node
        data class Variable(val name: String) : Node
        data class Conditional(
            val name: String,
            val whenTrue: List<Node>,
            val whenFalse: List<Node>
        ) : Node
    }

    private class ParseFailure(message: String) : Exception(message)

    fun render(template: String, values: Map<String, Any?>): String {
        val nodes = parse(compactTagOnlyLines(template))
        val raw = buildString { renderNodes(nodes, values, this) }
        return raw
            .replace(TRIPLE_NEWLINE, "\n\n")
            .trim()
    }

    /**
     * 只包含块标签（{{#if}} / {{else}} / {{/if}}）的行不保留换行，
     * 这样模板里为了可读性单独成行的条件标签不会在结果里留下空行。
     */
    private fun compactTagOnlyLines(template: String): String {
        val lines = template.split('\n')
        return buildString {
            lines.forEachIndexed { index, line ->
                val trimmed = line.trim()
                val tagOnly = trimmed.isNotEmpty() && BLOCK_TAG_LINE.matches(trimmed)
                append(if (tagOnly) trimmed else line)
                if (index < lines.lastIndex && !tagOnly) append('\n')
            }
        }
    }

    /** 校验模板语法、变量名和必填变量；返回空列表表示可以保存。 */
    fun validate(template: String, spec: SystemPromptSpec): List<ValidationError> {
        val errors = mutableListOf<ValidationError>()
        if (template.isBlank()) {
            errors += ValidationError("提示词不能为空")
            return errors
        }
        if (template.length > MAX_TEMPLATE_CHARS) {
            errors += ValidationError("提示词不能超过 $MAX_TEMPLATE_CHARS 个字符")
        }
        val nodes = try {
            parse(template)
        } catch (failure: ParseFailure) {
            errors += ValidationError(failure.message ?: "模板语法错误")
            return errors
        }
        val declared = spec.variables.associateBy { it.name }
        val used = linkedSetOf<String>()
        collectVariables(nodes, used)
        used.filterNot { it in declared }.forEach { unknown ->
            errors += ValidationError("未知变量 {{$unknown}}，请使用右侧列出的变量", unknown)
        }
        spec.variables.filter { it.required && it.name !in used }.forEach { missing ->
            errors += ValidationError("必须保留 {{${missing.name}}}（${missing.description}）", missing.name)
        }
        return errors
    }

    /** 供编辑器显示“当前模板使用了哪些变量”。语法错误时返回已扫描到的变量。 */
    fun referencedVariables(template: String): Set<String> = try {
        val used = linkedSetOf<String>()
        collectVariables(parse(template), used)
        used
    } catch (_: ParseFailure) {
        emptySet()
    }

    private fun parse(template: String): List<Node> {
        val root = mutableListOf<Node>()
        val stack = ArrayDeque<Frame>()
        var cursor = 0
        var current = root

        fun appendText(text: String) {
            if (text.isNotEmpty()) current += Node.Text(text)
        }

        while (cursor < template.length) {
            val open = template.indexOf("{{", cursor)
            if (open < 0) {
                appendText(template.substring(cursor))
                break
            }
            appendText(template.substring(cursor, open))
            val close = template.indexOf("}}", open + 2)
            if (close < 0) throw ParseFailure("{{ 没有对应的 }}（位置 $open）")
            val token = template.substring(open + 2, close).trim()
            cursor = close + 2
            when {
                token.startsWith("#if ") || token == "#if" -> {
                    val name = token.removePrefix("#if").trim()
                    if (!NAME.matches(name)) throw ParseFailure("{{#if}} 缺少变量名（位置 $open）")
                    val frame = Frame(name, current)
                    current += Node.Conditional(name, frame.whenTrue, frame.whenFalse)
                    stack.addLast(frame)
                    current = frame.whenTrue
                }
                token == "else" -> {
                    val frame = stack.lastOrNull() ?: throw ParseFailure("{{else}} 没有对应的 {{#if}}（位置 $open）")
                    if (frame.sawElse) throw ParseFailure("同一个 {{#if}} 只能有一个 {{else}}（位置 $open）")
                    frame.sawElse = true
                    current = frame.whenFalse
                }
                token == "/if" -> {
                    val frame = stack.removeLastOrNull() ?: throw ParseFailure("{{/if}} 没有对应的 {{#if}}（位置 $open）")
                    current = frame.parent
                }
                token.startsWith("/") -> throw ParseFailure("未知的结束标签 {{$token}}（位置 $open）")
                token.startsWith("#") -> throw ParseFailure("未知的块标签 {{$token}}（位置 $open）")
                token.isEmpty() -> throw ParseFailure("空的模板标签 {{}}（位置 $open）")
                !NAME.matches(token) -> throw ParseFailure("变量名只能包含字母、数字和下划线：{{$token}}（位置 $open）")
                else -> current += Node.Variable(token)
            }
        }
        if (stack.isNotEmpty()) {
            throw ParseFailure("{{#if ${stack.last().name}}} 缺少 {{/if}}")
        }
        return root
    }

    private fun renderNodes(nodes: List<Node>, values: Map<String, Any?>, out: StringBuilder) {
        nodes.forEach { node ->
            when (node) {
                is Node.Text -> out.append(node.value)
                is Node.Variable -> out.append(values[node.name].toPromptText())
                is Node.Conditional -> {
                    val branch = if (values[node.name].isPromptTruthy()) node.whenTrue else node.whenFalse
                    renderNodes(branch, values, out)
                }
            }
        }
    }

    private fun collectVariables(nodes: List<Node>, out: MutableSet<String>) {
        nodes.forEach { node ->
            when (node) {
                is Node.Text -> Unit
                is Node.Variable -> out += node.name
                is Node.Conditional -> {
                    out += node.name
                    collectVariables(node.whenTrue, out)
                    collectVariables(node.whenFalse, out)
                }
            }
        }
    }

    private fun Any?.toPromptText(): String = when (this) {
        null -> ""
        is String -> this
        else -> toString()
    }

    private fun Any?.isPromptTruthy(): Boolean = when (this) {
        null -> false
        is Boolean -> this
        is String -> isNotBlank()
        else -> true
    }

    private class Frame(val name: String, val parent: MutableList<Node>) {
        val whenTrue = mutableListOf<Node>()
        val whenFalse = mutableListOf<Node>()
        var sawElse = false
    }

    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val TRIPLE_NEWLINE = Regex("\\n{3,}")
    private val BLOCK_TAG_LINE = Regex("(\\{\\{\\s*(#if\\s+[A-Za-z_][A-Za-z0-9_]*|else|/if)\\s*\\}\\})+")
}
