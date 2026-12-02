package io.github.ilevs.peerlude.search

import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import java.io.IOException
import java.net.URLEncoder
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

// The open trackers that most public swarms announce to; a bare hash would wait on the DHT alone for its peers.
private const val OPEN_TRACKERS =
    "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce" +
        "&tr=udp%3A%2F%2Fopen.stealth.si%3A80%2Fannounce" +
        "&tr=udp%3A%2F%2Ftracker.torrent.eu.org%3A451%2Fannounce"
private const val RAW = "\$raw"

/**
 * A public tracker described by a Cardigann definition, the YAML format of Jackett and Prowlarr: where its search
 * is, which rows of the answer are releases, and where each row keeps its title, size, seeds and magnet. Searches
 * the definition's music categories. Only public definitions load: one with a login is refused, by the app's rule
 * of sources without accounts. [yaml] is read at the first use; [baseUrl] replaces the site's address in tests.
 */
class Cardigann(
    private val yaml: () -> String,
    private val client: () -> OkHttpClient,
    private val baseUrl: HttpUrl? = null,
) : TorrentSource {
    private val definition by lazy { parseDefinition(yaml()) }
    private val site by lazy { baseUrl ?: asText((definition["links"] as List<*>).first()).toHttpUrl() }
    private val search by lazy { definition.section("search") }
    private val categories by lazy { siteCategories(definition.section("caps")) }
    private val charset by lazy { runCatching { charset(asText(definition["encoding"])) }.getOrDefault(Charsets.UTF_8) }

    // The links found on a release's own page, by its id: the magnet and the .torrent are often both there.
    private val pageLinks = ConcurrentHashMap<String, List<String>>()

    override val name: String get() = asText(definition["name"])

    override fun search(query: String): List<SearchResult> {
        val keywords = applyFilters(query, search["keywordsfilters"]) { it }
        val vars = { path: String -> variable(path, keywords, query, null) }
        return (search["paths"] as List<*>).filterIsInstance<Map<*, *>>().flatMap { path ->
            rows(request(path, vars), path).mapNotNull { row ->
                result(row) { variable(it, keywords, query, row.fields) }
            }
        }
    }

    override fun magnet(result: SearchResult): String =
        result.magnet.ifEmpty { links(result).firstOrNull { it.startsWith("magnet:") }.orEmpty() }

    override fun torrentFile(result: SearchResult): ByteArray {
        val link =
            links(result).firstOrNull { it.startsWith("http") }
                ?: throw IOException("$name has no .torrent for ${result.title}")
        val bytes = get(Request.Builder().url(link).build())
        if (!isTorrentFile(bytes)) throw IOException("$name did not return a .torrent for ${result.title}")
        return bytes
    }

    private fun variable(
        path: String,
        keywords: String,
        query: String,
        fields: Map<String, String>?,
    ): Any? =
        when {
            path == "Keywords" -> keywords
            path == "Query.Keywords" || path == "Query.Q" -> query
            path == "Categories" -> categories.filterValues(::isMusic).keys.toList()
            path == "Today.Year" -> LocalDate.now().year.toString()
            path == "Config.sitelink" -> site.toString()
            path.startsWith("Config.") -> setting(definition, path.removePrefix("Config."))
            path.startsWith("Result.") -> fields?.get(path.removePrefix("Result."))
            else -> null
        }

    // Keywords in the path are URL-encoded, as Jackett does; inputs go as query parameters or a form.
    private fun request(
        path: Map<*, *>,
        vars: (String) -> Any?,
    ): String {
        val inherited = if (path["inheritinputs"] == false) emptyMap() else search.section("inputs")
        val inputs =
            (inherited + path.section("inputs")).map { (key, value) ->
                asText(key) to expandTemplate(asText(value), vars)
            }
        val form = inputs.filter { it.first != RAW }
        val encode = { value: String -> URLEncoder.encode(value, Charsets.UTF_8.name()) }
        val target =
            site.resolve(expandTemplate(asText(path["path"]), vars, encode)) ?: throw IOException("$name: bad path")
        val builder = Request.Builder()
        if (asText(path["method"]).equals("post", ignoreCase = true)) {
            builder.url(target).post(FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build())
        } else {
            val url = target.newBuilder().apply { form.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
            val raw = inputs.firstOrNull { it.first == RAW }?.second.orEmpty()
            builder.url(if (raw.isEmpty()) url.toString() else "$url${if (url.query == null) "?" else "&"}$raw")
        }
        search.section("headers").forEach { (key, value) ->
            builder.header(asText(key), asText((value as? List<*>)?.first() ?: value))
        }
        return String(get(builder.build()), charset)
    }

    private fun rows(
        body: String,
        path: Map<*, *>,
    ): List<Row> {
        val rows = search.section("rows")
        require("after" !in rows) { "$name: rows.after is not supported" }
        val selector = asText(rows["selector"])
        if (asText(path.section("response")["type"]) != "json") {
            return Jsoup.parse(body, site.toString()).select(selector).map(::HtmlRow)
        }
        require(":has(" !in selector) { "$name: :has in JSON is not supported" }
        val array = jsonAt(JSONTokener(body).nextValue(), selector) as? JSONArray
        return (0 until (array?.length() ?: 0)).mapNotNull { (array?.opt(it) as? JSONObject)?.let(::JsonRow) }
    }

    // A row's fields in the definition's order, since a field's template may use the ones before it.
    private fun result(
        row: Row,
        vars: (String) -> Any?,
    ): SearchResult? {
        search.section("fields").forEach { (key, block) ->
            runCatching { field(row, block as Map<*, *>, vars) }.getOrNull()?.let { row.fields[asText(key)] = it }
        }
        val fields = row.fields
        val title = fields["title"]?.trim().orEmpty()
        val download = fields["download"]?.takeIf { it.isNotBlank() }?.let(::absolute)
        val hash = fields["infohash"]?.takeIf { it.isNotBlank() }
        val named = "&dn=${URLEncoder.encode(title, Charsets.UTF_8.name())}"
        val magnet =
            listOfNotNull(fields["magnet"], download).firstOrNull { it.startsWith("magnet:") }
                ?: hash?.let { "magnet:?xt=urn:btih:$it$named$OPEN_TRACKERS" }
        val id = download ?: fields["details"]?.let(::absolute) ?: magnet
        val music = categories[fields["category"]]?.let(::isMusic) ?: true
        if (title.isEmpty() || id == null || !music) return null
        val size = cardigannSize(fields["size"].orEmpty())
        val seeds = cardigannCount(fields["seeders"].orEmpty())
        val leeches = cardigannCount(fields["leechers"].orEmpty())
        return SearchResult(id, title, name, size, seeds, leeches, magnet = magnet.orEmpty())
    }

    // Links on the release's page by the definition's download selectors, or the release's own link.
    private fun links(result: SearchResult): List<String> {
        val download = definition.section("download")
        val selectors = (download["selectors"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        if (selectors.isEmpty() || result.id.startsWith("magnet:")) return listOf(result.id)
        return pageLinks.getOrPut(result.id) {
            val page = HtmlRow(Jsoup.parse(String(get(Request.Builder().url(result.id).build()), charset), result.id))
            val vars = { path: String -> variable(path, "", "", null) }
            selectors.mapNotNull { selector ->
                runCatching { field(page, selector, vars) }.getOrNull()?.takeIf(String::isNotBlank)?.let(::absolute)
            }
        }
    }

    private fun absolute(link: String): String =
        if (link.startsWith("magnet:")) link else site.resolve(link)?.toString() ?: link

    private fun get(request: Request): ByteArray =
        client().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("$name: HTTP ${response.code}")
            checkNotNull(response.body).bytes()
        }
}

/** A Cardigann definition, refused unless it is public and needs no login. */
internal fun parseDefinition(yaml: String): Map<*, *> {
    val definition = Load(LoadSettings.builder().build()).loadFromString(yaml) as Map<*, *>
    require(definition["type"] == "public" && "login" !in definition) { "${definition["id"]} is not public" }
    return definition
}

internal fun Map<*, *>.section(key: String) = this[key] as? Map<*, *> ?: emptyMap<Any, Any>()

// A setting's default, the value Jackett uses until the user changes it.
internal fun setting(
    definition: Map<*, *>,
    name: String,
): Any? =
    (definition["settings"] as? List<*>)
        .orEmpty()
        .filterIsInstance<Map<*, *>>()
        .firstOrNull { it["name"] == name }
        ?.get("default")

// Newznab's audio categories without audiobooks and music videos.
internal fun isMusic(category: String) =
    category.startsWith("Audio") && category != "Audio/Audiobook" && category != "Audio/Video"

// The site's category ids with the Newznab categories they map to: "Audio", "Audio/Lossless" and so on.
internal fun siteCategories(caps: Map<*, *>): Map<String, String> {
    val mapped = (caps["categorymappings"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
    val plain = (caps["categories"] as? Map<*, *>).orEmpty()
    return plain.entries.associate { asText(it.key) to asText(it.value) } +
        mapped.associate { asText(it["id"]) to asText(it["cat"]) }
}

// A field's value: a template, one of several cases, or what its selector finds, then its filters.
internal fun field(
    row: Row,
    block: Map<*, *>,
    vars: (String) -> Any?,
): String? {
    val expand = { text: String -> expandTemplate(text, vars) }
    if ("text" in block) return applyFilters(expand(asText(block["text"])), block["filters"], expand)
    val case = (block["case"] as? Map<*, *>)?.entries?.firstOrNull { it.key == "*" || row.has(expand(asText(it.key))) }
    val selector = expand(asText(block["selector"]))
    val found =
        case?.let { asText(it.value) }
            ?: row.select(selector, block["attribute"]?.let(::asText), block["remove"]?.let(::asText))
    return when {
        found != null -> applyFilters(found, block["filters"], expand)
        "default" in block -> expand(asText(block["default"]))
        block["optional"] == true -> null
        else -> throw IOException("No $selector")
    }
}

internal abstract class Row {
    // The fields read so far, for the templates of the next ones.
    val fields = mutableMapOf<String, String>()

    abstract fun select(
        selector: String,
        attribute: String?,
        remove: String?,
    ): String?

    fun has(selector: String) = select(selector, null, null) != null
}

internal class HtmlRow(
    private val element: Element,
) : Row() {
    override fun select(
        selector: String,
        attribute: String?,
        remove: String?,
    ): String? {
        val found = (if (selector.isEmpty()) element else element.selectFirst(selector)) ?: return null
        val cleaned = remove?.let { css -> found.clone().also { it.select(css).remove() } } ?: found
        return if (attribute == null) cleaned.text() else cleaned.attr(attribute).takeIf { cleaned.hasAttr(attribute) }
    }
}

internal class JsonRow(
    private val json: JSONObject,
) : Row() {
    override fun select(
        selector: String,
        attribute: String?,
        remove: String?,
    ): String? = jsonAt(json, selector)?.takeUnless { it == JSONObject.NULL }?.let(::asText)
}

// "response.docs", "$" or "items.0.name" in a JSON answer.
internal fun jsonAt(
    root: Any,
    path: String,
): Any? =
    path.removePrefix("$").split('.').filter(String::isNotEmpty).fold(root as Any?) { node, key ->
        when (node) {
            is JSONObject -> node.opt(key)
            is JSONArray -> key.toIntOrNull()?.let(node::opt)
            else -> null
        }
    }
