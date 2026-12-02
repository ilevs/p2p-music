package io.github.ilevs.peerlude.search

import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * The part of Go's text/template that Cardigann definitions use: values like `.Keywords` or `.Config.sort`,
 * `if`/`else`/`end`, `range`, and the functions `or`, `and`, `not`, `eq`, `ne`, `re_replace` and `join`.
 * [vars] gives a value by its path without the dot ("Keywords", "Config.sort"); [encode] wraps every value printed,
 * as Jackett URL-encodes the values in a search path.
 */
internal fun expandTemplate(
    template: String,
    vars: (String) -> Any?,
    encode: (String) -> String = { it },
): String {
    if ("{{" !in template) return template
    val nodes = TemplateParser(TemplateTokens.findAll(template).toList(), template).parse()
    return StringBuilder().apply { TemplateRun(vars, encode, this).run(nodes, null) }.toString()
}

// Braces escaped: Android's ICU refuses a bare closing brace that the JVM takes, and the class did not load there.
private val TemplateTokens = Regex("""\{\{-?\s*(.*?)\s*-?\}\}|[^\{]+|\{""", RegexOption.DOT_MATCHES_ALL)

private sealed interface Node {
    data class Text(
        val text: String,
    ) : Node

    data class Print(
        val expression: String,
    ) : Node

    data class If(
        val condition: String,
        val then: List<Node>,
        val otherwise: List<Node>,
    ) : Node

    data class Range(
        val expression: String,
        val body: List<Node>,
    ) : Node
}

private class TemplateParser(
    private val tokens: List<MatchResult>,
    private val source: String,
) {
    private var next = 0

    fun parse(): List<Node> = block().also { require(next == tokens.size) { "Unbalanced template: $source" } }

    // Nodes up to an `else` or `end`, which is left for the caller.
    private fun block(): List<Node> {
        val nodes = mutableListOf<Node>()
        while (next < tokens.size) {
            val action = tokens[next].groups[1]?.value
            if (action == null) {
                nodes += Node.Text(tokens[next++].value)
            } else if (action == "end" || action == "else" || action.startsWith("else ")) {
                break
            } else {
                next++
                nodes += action(action)
            }
        }
        return nodes
    }

    private fun action(action: String): Node =
        when {
            action.startsWith("if ") -> conditional(action.removePrefix("if "))
            action.startsWith("range ") -> Node.Range(action.removePrefix("range "), block().also { end() })
            else -> Node.Print(action)
        }

    // `else if` is an `if` inside the `else` that shares the outer `end`.
    private fun conditional(condition: String): Node.If {
        val then = block()
        val action =
            tokens
                .getOrNull(next)
                ?.groups
                ?.get(1)
                ?.value
        next++
        return when {
            action == "else" -> Node.If(condition, then, block().also { end() })

            action?.startsWith(
                "else if ",
            ) == true -> Node.If(condition, then, listOf(conditional(action.drop(ELSE_IF))))

            else -> Node.If(condition, then, emptyList()).also { require(action == "end") { "No end: $source" } }
        }
    }

    private fun end() {
        require(
            tokens
                .getOrNull(next++)
                ?.groups
                ?.get(1)
                ?.value == "end",
        ) { "No end: $source" }
    }

    private companion object {
        const val ELSE_IF = "else if ".length
    }
}

private class TemplateRun(
    private val vars: (String) -> Any?,
    private val encode: (String) -> String,
    private val out: StringBuilder,
) {
    fun run(
        nodes: List<Node>,
        dot: Any?,
    ) {
        for (node in nodes) {
            when (node) {
                is Node.Text -> out.append(node.text)
                is Node.Print -> out.append(encode(asText(evaluate(node.expression, dot))))
                is Node.If -> run(if (truthy(evaluate(node.condition, dot))) node.then else node.otherwise, dot)
                is Node.Range -> (evaluate(node.expression, dot) as? Iterable<*>)?.forEach { run(node.body, it) }
            }
        }
    }

    private fun evaluate(
        expression: String,
        dot: Any?,
    ): Any? {
        val words = words(expression)
        val function = TemplateFunctions[words.firstOrNull()] ?: return value(expression, dot)
        return function(words.drop(1).map { value(it, dot) })
    }

    private fun value(
        word: String,
        dot: Any?,
    ): Any? =
        when {
            word == "." -> dot
            word.startsWith("(") -> evaluate(word.removeSurrounding("(", ")"), dot)
            word.startsWith('"') -> unquote(word)
            word.startsWith('.') -> vars(word.drop(1))
            else -> word
        }
}

private val TemplateFunctions: Map<String, (List<Any?>) -> Any?> =
    mapOf(
        "or" to { values -> values.firstOrNull(::truthy) ?: values.lastOrNull() },
        "and" to { values -> values.firstOrNull { !truthy(it) } ?: values.lastOrNull() },
        "not" to { values -> !truthy(values.firstOrNull()) },
        "eq" to { values -> values.drop(1).any { asText(it) == asText(values.firstOrNull()) } },
        "ne" to { values -> asText(values.getOrNull(0)) != asText(values.getOrNull(1)) },
        "re_replace" to { values -> reReplace(asText(values[0]), asText(values[1]), asText(values[2])) },
        "join" to { values -> (values[0] as? Iterable<*>)?.joinToString(asText(values.getOrNull(1))).orEmpty() },
    )

// Words of an action: quoted strings and parenthesised calls stay whole.
internal fun words(expression: String): List<String> {
    val words = mutableListOf<String>()
    var i = 0
    while (i < expression.length) {
        val c = expression[i]
        val end =
            when {
                c.isWhitespace() -> i + 1
                c == '"' -> closingQuote(expression, i) + 1
                c == '(' -> closingParenthesis(expression, i) + 1
                else -> expression.indexOfFirst(i) { it.isWhitespace() }
            }
        if (!c.isWhitespace()) words += expression.substring(i, end)
        i = end
    }
    return words
}

private fun String.indexOfFirst(
    from: Int,
    predicate: (Char) -> Boolean,
): Int = (from until length).firstOrNull { predicate(this[it]) } ?: length

private fun closingQuote(
    text: String,
    open: Int,
): Int {
    var i = open + 1
    while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
    return minOf(i, text.length - 1)
}

private fun closingParenthesis(
    text: String,
    open: Int,
): Int {
    var depth = 0
    var i = open
    while (i < text.length) {
        if (text[i] == '"') i = closingQuote(text, i)
        if (text[i] == '(') depth++
        if (text[i] == ')' && --depth == 0) return i
        i++
    }
    return text.length - 1
}

// A Go string literal: the escapes definitions use are \\ and \".
internal fun unquote(word: String): String =
    word
        .removeSurrounding("\"")
        .replace(Regex("""\\(.)""")) { if (it.groupValues[1] == "n") "\n" else it.groupValues[1] }

internal fun truthy(value: Any?): Boolean =
    when (value) {
        null -> false
        is Boolean -> value
        is String -> value.isNotEmpty()
        is Collection<*> -> value.isNotEmpty()
        else -> true
    }

internal fun asText(value: Any?): String =
    when (value) {
        null -> ""
        is Iterable<*> -> value.joinToString(",")
        else -> value.toString()
    }

private val Patterns = ConcurrentHashMap<String, Pattern>()

/**
 * A pattern written for .NET, where Jackett runs: \w and \W match any letter, Cyrillic too, and \p{IsBlock} names
 * a Unicode block, which Java spells \p{InBlock}.
 */
internal fun dotNetPattern(pattern: String): Pattern =
    Patterns.getOrPut(pattern) {
        val java = pattern.replace("\\p{Is", "\\p{In")
        // Android refuses the flag: its ICU patterns treat \w as Unicode already.
        runCatching { Pattern.compile(java, Pattern.UNICODE_CHARACTER_CLASS) }.getOrElse { Pattern.compile(java) }
    }

internal fun reReplace(
    input: String,
    pattern: String,
    replacement: String,
): String = dotNetPattern(pattern).matcher(input).replaceAll(replacement.replace("\\", "\\\\"))
