package io.github.ilevs.peerlude.catalog

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToLong

// Another edition of a track (a remaster, a vinyl rip with longer gaps) runs a few seconds longer or shorter,
// and its lines then come early or late: such lyrics are shown without times.
private const val SAME_RECORDING_MS = 3_000L
private const val MS_PER_SECOND = 1_000.0
private const val MS_PER_MINUTE = 60_000L

/** One line of lyrics; [timeMs] is when it is sung, 0 in lyrics without times. */
data class LyricLine(
    val timeMs: Long,
    val text: String,
)

/** A track's lyrics; [synced] when the line times fit this recording. */
data class Lyrics(
    val lines: List<LyricLine>,
    val synced: Boolean,
)

/** Lyrics from lrclib.net: an open database of synced lyrics, no key or account. */
class LrcLib(
    private val client: OkHttpClient,
    private val baseUrl: HttpUrl = "https://lrclib.net/".toHttpUrl(),
) {
    // A track played again, or the player opened again, shows its lyrics at once. Absent lyrics are kept too.
    private val cache = ConcurrentHashMap<String, Result<Lyrics?>>()

    /** The lyrics of [track] by [artist] that last [durationMs], or null when lrclib.net has none. */
    fun find(
        artist: String,
        track: String,
        durationMs: Long,
    ): Lyrics? {
        val key = "$artist|$track|$durationMs"
        cache[key]?.let { return it.getOrNull() }
        val url =
            baseUrl
                .newBuilder()
                .addPathSegments("api/search")
                .addQueryParameter("artist_name", artist)
                .addQueryParameter("track_name", track)
                .build()
        val found = pickLyrics(getText(client, url, "lrclib"), durationMs)
        cache[key] = Result.success(found)
        return found
    }
}

/**
 * Of lrclib.net's answer, the synced lyrics of the recording closest to [durationMs] within a few seconds;
 * otherwise any lyrics, without times.
 */
internal fun pickLyrics(
    json: String,
    durationMs: Long,
): Lyrics? {
    val records = JSONArray(json)
    val all = (0 until records.length()).map(records::getJSONObject).filterNot { it.optBoolean("instrumental") }
    val synced =
        all
            .filter { it.text("syncedLyrics") != null }
            .map { it to abs((it.optDouble("duration", 0.0) * MS_PER_SECOND).roundToLong() - durationMs) }
            .filter { (_, off) -> off <= SAME_RECORDING_MS }
            .minByOrNull { (_, off) -> off }
            ?.first
    if (synced != null) return Lyrics(parseLrc(synced.getString("syncedLyrics")), synced = true)
    return all.firstNotNullOfOrNull { it.text("plainLyrics") ?: it.text("syncedLyrics") }?.let { text ->
        val lines = parseLrc(text).ifEmpty { text.lines().map { LyricLine(0, it.trim()) } }
        Lyrics(lines.map { it.copy(timeMs = 0) }, synced = false)
    }
}

// lrclib.net sends null for absent lyrics, which optString would turn into "null".
private fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name).ifBlank { null }

// "[01:02.34]" or "[01:02]"; a line may carry several when it is sung again.
private val Stamp = Regex("""\[(\d+):(\d{1,2}(?:[.:]\d+)?)]""")

/** The timed lines of an LRC text, in time order; tags such as "[ar:...]" and untimed lines are dropped. */
internal fun parseLrc(lrc: String): List<LyricLine> =
    lrc
        .lines()
        .flatMap { line ->
            val stamps = Stamp.findAll(line).toList()
            val text =
                line
                    .substring(
                        stamps
                            .lastOrNull()
                            ?.range
                            ?.last
                            ?.plus(1) ?: 0,
                    ).trim()
            stamps.map { stamp ->
                val (minutes, seconds) = stamp.destructured
                val secondsMs = (seconds.replace(':', '.').toDouble() * MS_PER_SECOND).roundToLong()
                LyricLine(minutes.toLong() * MS_PER_MINUTE + secondsMs, text)
            }
        }.sortedBy { it.timeMs }

/** The line sung at [positionMs], or -1 before the first. */
internal fun currentLine(
    lines: List<LyricLine>,
    positionMs: Long,
): Int = lines.indexOfLast { it.timeMs <= positionMs }

// "01 - ", "01. ", "1-01 ", "A1 " before the title in a file name.
private val TrackNumber = Regex("""^\s*([A-D]?\d{1,3}([.\-]\d{1,3})?)[\s._\-)]+""", RegexOption.IGNORE_CASE)

/** The track's title in a file name such as "01. Artist - Title": without its number and the [artist]. */
internal fun trackTitle(
    fileTitle: String,
    artist: String,
): String {
    val title = fileTitle.replace('_', ' ').replace(TrackNumber, "").trim()
    val dash = title.indexOf(" - ")
    val before = if (dash > 0) title.substring(0, dash) else return title
    val byArtist = artist.isNotBlank() && normalize(before) == normalize(artist)
    return if (byArtist) title.substring(dash + " - ".length).trim() else title
}
