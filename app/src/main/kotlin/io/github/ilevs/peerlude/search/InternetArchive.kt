package io.github.ilevs.peerlude.search

import io.github.ilevs.peerlude.playback.AudioFile
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

const val ARCHIVE = "Internet Archive"

private const val MAX_ITEMS = 20

// Lucene's special characters: a title with a colon or a bracket must not break the query.
private val QuerySyntax = Regex("""[+\-!(){}\[\]^"~*?:\\/&|]""")

// Audio formats archive.org serves, the preferred first: lossless, then the best lossy one an item has.
private val Formats =
    listOf("Flac", "24bit Flac", "VBR MP3", "320Kbps MP3", "256Kbps MP3", "MP3", "128Kbps MP3", "Ogg Vorbis")

/**
 * archive.org: free and public audio (netlabels, live recordings, the Free Music Archive and more) played straight
 * over HTTP, no account, no torrent. Blocking calls: use them off the main thread.
 */
class InternetArchive(
    private val client: () -> OkHttpClient,
    private val baseUrl: HttpUrl = "https://archive.org".toHttpUrl(),
) {
    /** The audio items whose creator and title hold [artist] and [title], the most downloaded first. */
    fun search(
        artist: String,
        title: String,
    ): List<SearchResult> {
        val url =
            baseUrl
                .newBuilder()
                .addPathSegment("advancedsearch.php")
                .addQueryParameter(
                    "q",
                    "mediatype:audio AND creator:(${terms(artist)}) AND title:(${terms(title)}) " +
                        "AND -access-restricted-item:true",
                ).apply {
                    listOf(
                        "identifier",
                        "title",
                        "creator",
                        "item_size",
                    ).forEach { addQueryParameter("fl[]", it) }
                }.addQueryParameter("sort[]", "downloads desc")
                .addQueryParameter("rows", MAX_ITEMS.toString())
                .addQueryParameter("output", "json")
                .build()
        return parseArchiveSearch(get(url))
    }

    /** The tracks of the item [id] in its best format, playable over HTTP; none when it has no free audio. */
    fun files(id: String): List<AudioFile> {
        val download =
            baseUrl
                .newBuilder()
                .addPathSegment("download")
                .addPathSegment(id)
                .build()
        return parseArchiveFiles(
            get(
                baseUrl
                    .newBuilder()
                    .addPathSegment("metadata")
                    .addPathSegment(id)
                    .build(),
            ),
            download,
        )
    }

    /** Fetches the first [bytes] of the file at [url], as the player would to start it; throws when it can't. */
    fun opening(
        url: String,
        bytes: Long,
    ) {
        val request =
            Request
                .Builder()
                .url(url)
                .header("Range", "bytes=0-${bytes - 1}")
                .build()
        client().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("$ARCHIVE: HTTP ${response.code}")
            // archive.org honours Range (206), so this is the opening only.
            checkNotNull(response.body).bytes()
        }
    }

    private fun get(url: HttpUrl): String =
        client().newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("$ARCHIVE: HTTP ${response.code}")
            checkNotNull(response.body).string()
        }
}

internal fun terms(text: String) = text.replace(QuerySyntax, " ").trim()

// A field archive.org gives as a string or, when there are several, as an array.
private fun JSONObject.field(name: String): String =
    when (val value = opt(name)) {
        is JSONArray -> (0 until value.length()).joinToString(", ") { value.optString(it) }
        null -> ""
        else -> value.toString()
    }

internal fun parseArchiveSearch(json: String): List<SearchResult> {
    val docs = JSONObject(json).getJSONObject("response").getJSONArray("docs")
    return (0 until docs.length()).map { i ->
        val doc = docs.getJSONObject(i)
        SearchResult(
            id = doc.getString("identifier"),
            title = archiveTitle(doc.field("creator"), doc.field("title")),
            category = "",
            sizeBytes = doc.optLong("item_size"),
            seeds = 0,
            leeches = 0,
            source = ARCHIVE,
        )
    }
}

/** The item's audio files in the first of [Formats] it has, in track order, with their URLs under [download]. */
internal fun parseArchiveFiles(
    json: String,
    download: HttpUrl,
): List<AudioFile> {
    val item = JSONObject(json)
    val restricted =
        item.optBoolean("is_dark") || item.optJSONObject("metadata")?.field("access-restricted-item") == "true"
    val all = item.optJSONArray("files")?.takeUnless { restricted } ?: JSONArray()
    val files = (0 until all.length()).map(all::getJSONObject).filter { it.field("private") != "true" }
    val format = Formats.firstOrNull { format -> files.any { it.field("format") == format } }
    return files
        .filter { it.field("format") == format }
        .sortedWith(compareBy({ trackNumber(it) }, { it.field("name") }))
        .mapIndexed { i, file ->
            val name = file.field("name")
            val url = download.newBuilder().addPathSegments(name).build()
            AudioFile(i, name, file.field("size").toLongOrNull() ?: 0, url.toString())
        }
}

// "01", or "2/36" for track 2 of 36; files without one go last.
private fun trackNumber(file: JSONObject) = file.field("track").substringBefore('/').toIntOrNull() ?: Int.MAX_VALUE

// "Creator - Title", unless the title names its creator already, as uploads often do.
private fun archiveTitle(
    creator: String,
    title: String,
) = if (creator.isEmpty() || title.contains(creator, ignoreCase = true)) title else "$creator - $title"
