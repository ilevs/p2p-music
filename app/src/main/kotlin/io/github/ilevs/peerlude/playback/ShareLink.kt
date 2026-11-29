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

/**
 * The page a shared link opens. What it shares is in the part after "#", which browsers never send to the server:
 * a magnet or a `slsk://` link, as they are. The page opens Peerlude, or shows the link and where to get the app.
 */
const val SHARE_PAGE = "https://ilevs.github.io/p2p-music/open/"

private const val SLSK = "slsk://"
private val FileParam = Regex("&so=(\\d+)")
private val NotWord = Regex("[^\\p{L}\\p{N}]+")

// The folder and the one above it name the album well enough for a search: "Artist\Album (2001)".
private const val QUERY_FOLDERS = 2

/** The link to send for [target], a magnet or a `slsk://` link. */
fun shareLink(target: String): String = "$SHARE_PAGE#$target"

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
 * The magnet or `slsk://` link in a link the app was opened with: a shared page link (any host, so links of a
 * renamed repository still open), a magnet, or a `slsk://` link. Null for anything else.
 */
fun linkTarget(link: String): String? {
    val target = if (link.startsWith("https://")) link.substringAfter('#', "") else link
    return target.takeIf { it.startsWith("magnet:?") || it.startsWith(SLSK) }
}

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
 */
fun slskLink(file: SoulseekFile): String =
    SLSK + (listOf(file.user) + file.path.split('\\', '/')).joinToString("/") { encode(it) }

/** The user and the path (with Soulseek's backslashes) of a `slsk://` link, or null. */
fun parseSlskLink(link: String): Pair<String, String>? {
    val parts = link.removePrefix(SLSK).split('/').map { decode(it) }
    return if (link.startsWith(SLSK) && parts.size >= 2 && parts.none { it.isEmpty() }) {
        parts[0] to parts.drop(1).joinToString("\\")
    } else {
        null
    }
}

private fun encode(text: String) = URLEncoder.encode(text, Charsets.UTF_8.name()).replace("+", "%20")

private fun decode(text: String) = URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8.name())

/**
 * The folder of [path], shared on Soulseek by [owner], found by a search for the folder's name: the protocol has
 * no way to list one folder of a user, and the search answer holds each file's size, which a download needs.
 * The shared file is asked for first, the rest of the folder after it. Logs in with [user]'s account.
 */
internal fun soulseekFolder(
    soulseek: SoulseekEngine,
    user: UserSettings,
    owner: String,
    path: String,
): OpenedAlbum {
    connectSoulseek(soulseek, user, text(R.string.link_to_soulseek))
    val folder = SoulseekFile(owner, path, 0).folder
    val name = folder.substringAfterLast('\\')
    val query =
        folder
            .split('\\')
            .takeLast(QUERY_FOLDERS)
            .joinToString(" ")
            .replace(NotWord, " ")
            .trim()
    val files =
        soulseek
            .search(query) { found -> found.any { it.user == owner } }
            .filter { it.user == owner && it.folder == folder && isAudioFile(it.name) }
            .sortedBy { it.path }
    if (files.isEmpty()) throw IOException(text(R.string.link_soulseek_gone, owner, name))
    files.sortedBy { it.path != path }.forEach { runCatching { soulseek.download(it) } }
    return OpenedAlbum(null, name, files.mapIndexed { i, f -> AudioFile(i, f.name, f.size, f.toUri()) })
}
