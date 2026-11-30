package io.github.ilevs.peerlude.catalog

import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.ilevs.peerlude.toAlbum
import io.github.ilevs.peerlude.toJson
import org.json.JSONArray
import org.json.JSONObject
import java.util.logging.Logger

// Rows kept, newest first: about 40 searches' worth of albums and tracks, some 300 KB of JSON.
private const val SEEN_KEPT = 2_000

// Rows of each kind a search adds and shows from what was seen.
private const val SEEN_SHOWN = 25

private const val SEEN = "seen"
private const val NANOS_IN_MS = 1_000_000

private val log = Logger.getLogger("peerlude")

/**
 * The albums and tracks the search has shown, found again as the user types: at once, before any catalog answers,
 * and offline. shortcut: a scan of [SEEN_KEPT] rows, a few ms; an FTS4 table if it is to hold far more.
 */
class SeenIndex(
    private val prefs: SharedPreferences,
) {
    private val rows: MutableList<FoundTrack> by lazy { parseSeen(prefs.getString(SEEN, null) ?: "[]") }

    /** The albums of [known] and those seen, then the tracks seen, whose names [query] starts to type. */
    fun find(
        query: String,
        known: List<Album>,
    ): Pair<List<Album>, List<FoundTrack>> {
        val started = System.nanoTime()
        val seen = synchronized(rows) { rows.toList() }
        val albums = (known + seen.filter { it.title.isEmpty() }.map { it.album }).distinctBy { it.id }
        val tracks = seen.filter { it.title.isNotEmpty() }
        val found =
            albums.filter { typed(query, "${it.artist} ${it.title}") }.take(SEEN_SHOWN) to
                tracks.filter { typed(query, "${it.album.artist} ${it.title} ${it.album.title}") }.take(SEEN_SHOWN)
        val ms = (System.nanoTime() - started) / NANOS_IN_MS
        log.info { "seen «$query»: ${found.first.size} albums, ${found.second.size} tracks of ${seen.size} in $ms ms" }
        return found
    }

    /** Remembers the top of a search's [albums] and [tracks], newest first. */
    fun add(
        albums: List<Album>,
        tracks: List<FoundTrack>,
    ) {
        val added = albums.take(SEEN_SHOWN).map { FoundTrack("", it) } + tracks.take(SEEN_SHOWN)
        val json =
            synchronized(rows) {
                val keys = added.map { it.title to it.album.id }.toSet()
                rows.removeAll { (it.title to it.album.id) in keys }
                rows.addAll(0, added)
                while (rows.size > SEEN_KEPT) rows.removeAt(rows.lastIndex)
                JSONArray(rows.map { JSONObject().put("track", it.title).put("album", it.album.toJson()) }).toString()
            }
        prefs.edit { putString(SEEN, json) }
    }
}

/** Whether every word of [query] starts a word of [name], as a name being typed does. */
internal fun typed(
    query: String,
    name: String,
): Boolean {
    val words = normalize(name).split(' ')
    val starts = normalize(query).split(' ').filter(String::isNotEmpty)
    return starts.isNotEmpty() && starts.all { start -> words.any { it.startsWith(start) } }
}

internal fun parseSeen(json: String): MutableList<FoundTrack> {
    val array = JSONArray(json)
    return (0 until array.length())
        .map(array::getJSONObject)
        .mapTo(mutableListOf()) { FoundTrack(it.optString("track"), it.getJSONObject("album").toAlbum()) }
}
