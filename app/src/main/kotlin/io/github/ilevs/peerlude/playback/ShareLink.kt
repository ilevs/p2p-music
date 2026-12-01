package io.github.ilevs.peerlude.playback

import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.UserSettings
import io.github.ilevs.peerlude.catalog.connectSoulseek
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.SoulseekFile
import io.github.ilevs.peerlude.engine.isAudioFile
import io.github.ilevs.peerlude.engine.parseSoulseekUri
import io.github.ilevs.peerlude.engine.parseTorrentUri
import io.github.ilevs.peerlude.engine.toUri
import io.github.ilevs.peerlude.text
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.logging.Logger

private const val SLSK = "slsk://"
private val LinkPattern = Regex("(magnet:\\?|slsk://)\\S+")
private val FileParam = Regex("&so=(\\d+)")
private val SizeParam = Regex("\\?size=(\\d+)$")
private val NotWord = Regex("[^\\p{L}\\p{N}]+")

private const val QUERY_WORDS = 3
private const val MIN_WORD = 3

// Answers can be slow right after a login, as when a link starts the app: each round is two searches.
private const val LINK_ROUNDS = 2
private val log = Logger.getLogger("peerlude")

/** What to share of the track playing: its release's magnet pointing at it, or its `slsk://` link. */
fun StreamController.shareTarget(): String? {
    val id = player.currentMediaItem?.mediaId.orEmpty()
    val slsk = parseSoulseekUri(id)
    val ref = parseTorrentUri(id)
    return when {
        slsk != null -> slskLink(slsk)
        ref != null -> engine.find(ref.hash)?.makeMagnetUri()?.let { magnetOfFile(it, ref.fileIndex) }
        else -> null
    }
}

/**
 * The first magnet or `slsk://` link in [text]: a link the app was opened with, a page link of older versions
 * (any host), or a shared message pasted whole into the search. Null when there is none. Some messengers copy
 * "&" as "&amp;", which is undone.
 */
fun linkTarget(text: String): String? = LinkPattern.find(text.replace("&amp;", "&"))?.value

/** [magnet] pointing at its file [index]: BEP 53 "select only", which torrent clients read too. */
fun magnetOfFile(
    magnet: String,
    index: Int,
): String = "$magnet&so=$index"

/** The file a magnet points at, and the magnet without it: libtorrent would download only that file. */
fun splitMagnetFile(magnet: String): Pair<String, Int?> =
    magnet.replace(FileParam, "") to
        FileParam
            .find(magnet)
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull()

/**
 * `slsk://<user>/<path>`, the link Nicotine+ and other Soulseek clients open; the path's backslashes become slashes.
 * Peerlude adds `?size=<bytes>`: a download needs the size, so the shared track plays even when a search does not
 * find its folder.
 */
fun slskLink(file: SoulseekFile): String =
    SLSK + (listOf(file.user) + file.path.split('\\', '/')).joinToString("/") { encode(it) } +
        if (file.size > 0) "?size=${file.size}" else ""

/** The file of a `slsk://` link, with Soulseek's backslashes and size 0 when the link has none; or null. */
fun parseSlskLink(link: String): SoulseekFile? {
    val size =
        SizeParam
            .find(link)
            ?.groupValues
            ?.get(1)
            ?.toLongOrNull() ?: 0
    val parts =
        link
            .replace(SizeParam, "")
            .removePrefix(SLSK)
            .split('/')
            .map { decode(it) }
    return if (link.startsWith(SLSK) && parts.size >= 2 && parts.none { it.isEmpty() }) {
        SoulseekFile(parts[0], parts.drop(1).joinToString("\\"), size)
    } else {
        null
    }
}

private fun encode(text: String) = URLEncoder.encode(text, Charsets.UTF_8.name()).replace("+", "%20")

private fun decode(text: String) = URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8.name())

/**
 * The folder of the [shared] file, found by a search for the folder's name: the search answer holds each file's
 * size, which a download needs.
 * The shared file is asked for first, the rest of the folder after it. Logs in with [user]'s account.
 */
internal fun soulseekFolder(
    soulseek: SoulseekEngine,
    user: UserSettings,
    shared: SoulseekFile,
): OpenedAlbum {
    connectSoulseek(soulseek, user, text(R.string.link_to_soulseek))
    val (owner, path) = shared.user to shared.path
    val folder = shared.folder
    val name = folder.substringAfterLast('\\')
    // The folder name's longest words: a long name's short tokens ("5.1", "ed.") can make a search miss.
    val words =
        name
            .split(NotWord)
            .filter { it.length >= MIN_WORD }
            .sortedByDescending { it.length }
            .take(QUERY_WORDS)
            .joinToString(" ")
            .ifEmpty { name }
    // The owner's shares first, then everyone's: neither answered every time in CI (2026-11-30). The parent
    // folder (often the artist) leads the second query, as one query holds the answers of one search only.
    val parent = folder.substringBeforeLast('\\', "").substringAfterLast('\\').replace(NotWord, " ")
    val find = { query: String, by: String? ->
        val all = soulseek.search(query, by) { answers -> answers.any { it.user == owner && it.folder == folder } }
        val owners = all.count { it.user == owner }
        log.info { "slsk link «$query» of ${by ?: "everyone"}: ${all.size} answers, $owners of $owner" }
        all.filter { it.user == owner && it.folder == folder && isAudioFile(it.name) }
    }
    // A link with the size starts its track at once, and its folder gets one round.
    if (shared.size > 0) runCatching { soulseek.download(shared) }
    val found =
        (1..if (shared.size > 0) 1 else LINK_ROUNDS)
            .asSequence()
            .map { find(words, owner).ifEmpty { find("$parent $words".trim(), null) } }
            .firstOrNull { it.isNotEmpty() }
            // The shared track alone when its link gives its size: users often answer no search (CI, 2026-12-01).
            ?: listOf(shared).filter { it.size > 0 }
    val files = found.sortedBy { it.path }
    if (files.isEmpty()) throw IOException(text(R.string.link_soulseek_gone, owner, name))
    files.sortedBy { it.path != path }.forEach { runCatching { soulseek.download(it) } }
    return OpenedAlbum(null, name, files.mapIndexed { i, f -> AudioFile(i, f.name, f.size, f.toUri()) })
}
