package io.github.ilevs.peerlude.search

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.parser.Parser
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.pow

private const val KILO = 1024.0

/** A field's [filters] from a Cardigann definition, applied in order; [expand] fills templates in their arguments. */
internal fun applyFilters(
    value: String,
    filters: Any?,
    expand: (String) -> String,
): String =
    (filters as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().fold(value) { text, filter ->
        val args =
            when (val raw = filter["args"]) {
                null -> emptyList()
                is List<*> -> raw.map { expand(asText(it)) }
                else -> listOf(expand(asText(raw)))
            }
        applyFilter(asText(filter["name"]), text, args)
    }

private fun applyFilter(
    name: String,
    text: String,
    args: List<String>,
): String =
    TextFilters[name]?.invoke(text)
        ?: when (name) {
            "replace" -> text.replace(args[0], args[1])
            "re_replace" -> reReplace(text, args[0], args[1])
            "regexp" -> regexp(text, args[0])
            "split" -> split(text, args[0], args[1].toInt())
            "trim" -> if (args.isEmpty()) text.trim() else text.trim { it in args[0] }
            "append" -> text + args[0]
            "prepend" -> args[0] + text
            "querystring" -> text.toHttpUrlOrNull()?.queryParameter(args[0]) ?: queryOf(text, args[0])
            else -> throw IllegalArgumentException("Unknown Cardigann filter $name")
        }

// Dates and the checks for Jackett's own listing are left as they are: the app shows no dates and matches names.
private val Unchanged: (String) -> String = { it }
private val TextFilters: Map<String, (String) -> String> =
    mapOf<String, (String) -> String>(
        "tolower" to { it.lowercase() },
        "toupper" to { it.uppercase() },
        "urldecode" to { URLDecoder.decode(it, Charsets.UTF_8.name()) },
        "urlencode" to { URLEncoder.encode(it, Charsets.UTF_8.name()) },
        "htmldecode" to { Parser.unescapeEntities(it, false) },
    ) +
        listOf("dateparse", "timeparse", "timeago", "reltime", "fuzzytime", "andmatch", "validfilename", "diacritics")
            .associateWith { Unchanged }

// The first group of the first match, or the whole match when the pattern has no group; "" without a match.
private fun regexp(
    text: String,
    pattern: String,
): String {
    val matcher = dotNetPattern(pattern).matcher(text)
    return when {
        !matcher.find() -> ""
        matcher.groupCount() == 0 -> matcher.group()
        else -> matcher.group(1).orEmpty()
    }
}

// A negative index counts from the end, as in Jackett.
private fun split(
    text: String,
    separator: String,
    index: Int,
): String {
    val parts = text.split(separator)
    return parts.getOrElse(if (index < 0) parts.size + index else index) { "" }
}

private fun queryOf(
    link: String,
    name: String,
): String =
    link
        .substringAfter('?')
        .split('&')
        .map { it.split('=', limit = 2) }
        .firstOrNull { it[0] == name }
        ?.getOrNull(1)
        .orEmpty()

private val SizePattern = Regex("""([\d.,]+)\s*([KMGTP]?)(i?)B?""", RegexOption.IGNORE_CASE)

/** "802.50 MB", "1,4 GiB", "3.2GB" or plain bytes as Jackett reads them; 0 when it is not a size. */
internal fun cardigannSize(text: String): Long {
    val match = SizePattern.find(text.replace(' ', ' ')) ?: return 0L
    val (digits, unit) = match.destructured
    // "1,234.5" has thousands commas; "1,4" alone is a decimal comma.
    val number = if ('.' in digits) digits.replace(",", "") else digits.replace(',', '.')
    val power = if (unit.isEmpty()) 0 else "KMGTP".indexOf(unit.uppercase()) + 1
    return ((number.toDoubleOrNull() ?: 0.0) * KILO.pow(power)).toLong()
}

/** Seeds and leeches: "1,234" or "1 234" to 1234; 0 when there is no number. */
internal fun cardigannCount(text: String): Int = text.filter(Char::isDigit).take(MAX_DIGITS).toIntOrNull() ?: 0

private const val MAX_DIGITS = 9
