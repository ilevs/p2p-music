package io.github.ilevs.peerlude

import android.content.Context
import androidx.core.content.edit
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.withLike
import io.github.ilevs.peerlude.engine.TorrentRef
import io.github.ilevs.peerlude.engine.toUri
import io.github.ilevs.peerlude.library.Use
import io.github.ilevs.peerlude.search.ProxySettings
import io.github.ilevs.peerlude.search.ProxyType
import org.json.JSONArray
import org.json.JSONObject

/** What the user typed on the settings screen. Kept only on this device (backups are off). */
data class UserSettings(
    val proxyHost: String = "",
    val proxyPort: String = "",
    val proxyUser: String = "",
    val proxyPassword: String = "",
    val proxyType: ProxyType = ProxyType.SOCKS5,
    val seeding: Boolean = true,
    // On by default: an album played or prefetched before starts at once, offline too.
    val cacheDownloaded: Boolean = true,
    val cachePlayed: Boolean = true,
    // Gigabytes of downloaded torrents to keep; blank keeps all.
    val cacheLimitGb: String = DEFAULT_CACHE_LIMIT_GB,
    val soulseekLogin: String = "",
    val soulseekPassword: String = "",
    // 0 is off: tracks of a gapless album must join without a mix.
    val crossfadeSeconds: Int = 0,
    // Found tracks whose opening is fetched before a tap, about two phone screens (ilia, 2026-11-30); 5-9 MB each.
    val tracksAhead: Int = DEFAULT_TRACKS_AHEAD,
)

/** Null when the proxy is not filled in, so requests go direct. */
fun UserSettings.proxy(): ProxySettings? {
    val port = proxyPort.trim().toIntOrNull()?.takeIf { it in 1..MAX_PORT }
    return if (proxyHost.isBlank() ||
        port == null
    ) {
        null
    } else {
        ProxySettings(proxyHost.trim(), port, proxyUser, proxyPassword, proxyType)
    }
}

/**
 * Which torrent files of earlier sessions stay on disk, by infohash and file index: [played] tracks by
 * [UserSettings.cachePlayed], everything else downloaded by [UserSettings.cacheDownloaded]. Null keeps all.
 */
fun UserSettings.keepFile(played: Set<String>): ((String, Int) -> Boolean)? =
    if (cachePlayed && cacheDownloaded) {
        null
    } else {
        { hash, index -> if (TorrentRef(hash, index).toUri() in played) cachePlayed else cacheDownloaded }
    }

// Fits next to the system on a 32 GB head unit, and holds about 300 MP3 albums or 30 hi-res ones.
private const val DEFAULT_CACHE_LIMIT_GB = "10"
private const val DEFAULT_TRACKS_AHEAD = 16
private const val MAX_PORT = 65_535
private const val LIBRARY_SIZE = 100

/** An album played before, with the torrent that holds it, so it plays again without the tracker. */
data class SavedAlbum(
    val album: Album,
    val hash: String,
)

/** Where playback was when the app last saved it. */
data class LastPlayed(
    val hash: String,
    val fileIndex: Int,
    val positionMs: Long,
)

internal fun Album.toJson(): JSONObject =
    JSONObject()
        .put("id", id)
        .put("title", title)
        .put("artist", artist)
        .put("year", year)
        .put("cover", cover)

// Older versions saved no "cover".
internal fun JSONObject.toAlbum(): Album =
    Album(getString("id"), getString("title"), getString("artist"), getString("year"), optString("cover"))

/** One saved album as JSON: the form kept in settings and written to the export file. */
internal fun SavedAlbum.toJson(): JSONObject = album.toJson().put("hash", hash)

internal fun JSONObject.toSavedAlbum(): SavedAlbum = SavedAlbum(toAlbum(), getString("hash"))

internal fun parseLibrary(json: String): List<SavedAlbum> {
    val array = JSONArray(json)
    return (0 until array.length()).map { array.getJSONObject(it).toSavedAlbum() }
}

/** A liked track: its catalog album, and the track's title as the player shows it. */
data class LikedTrack(
    val album: Album,
    val title: String,
) {
    val key: String get() = "${album.id}/$title"
}

internal fun LikedTrack.toJson(): JSONObject = album.toJson().put("track", title)

internal fun parseTracks(json: String): List<LikedTrack> {
    val array = JSONArray(json)
    return (0 until array.length()).map {
        val item = array.getJSONObject(it)
        LikedTrack(item.toAlbum(), item.getString("track"))
    }
}

/** Each artist of [albums] once, the one that came into the library last ([added], millis by name) first. */
internal fun newestArtists(
    albums: List<Album>,
    added: Map<String, Long>,
): List<Album> = albums.distinctBy { it.artist }.sortedByDescending { added[it.artist] ?: 0L }

internal fun parseAlbums(json: String): List<Album> {
    val array = JSONArray(json)
    return (0 until array.length()).map { array.getJSONObject(it).toAlbum() }
}

/** The newest [LIBRARY_SIZE] played albums, and every liked one older than that: it keeps its release. */
internal fun trimHistory(
    history: List<SavedAlbum>,
    liked: Set<String>,
): List<SavedAlbum> = history.filterIndexed { i, saved -> i < LIBRARY_SIZE || saved.album.id in liked }

class SettingsStore(
    context: Context,
) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(): UserSettings =
        UserSettings(
            proxyHost = prefs.getString(PROXY_HOST, "").orEmpty(),
            proxyPort = prefs.getString(PROXY_PORT, "").orEmpty(),
            proxyUser = prefs.getString(PROXY_USER, "").orEmpty(),
            proxyPassword = prefs.getString(PROXY_PASSWORD, "").orEmpty(),
            // Settings saved before the choice existed had only SOCKS5.
            proxyType = ProxyType.entries.find { it.name == prefs.getString(PROXY_TYPE, null) } ?: ProxyType.SOCKS5,
            seeding = prefs.getBoolean(SEEDING, true),
            cacheDownloaded = prefs.getBoolean(CACHE_DOWNLOADED, true),
            cachePlayed = prefs.getBoolean(CACHE_PLAYED, true),
            cacheLimitGb = prefs.getString(CACHE_LIMIT_GB, DEFAULT_CACHE_LIMIT_GB).orEmpty(),
            soulseekLogin = prefs.getString(SOULSEEK_LOGIN, "").orEmpty(),
            soulseekPassword = prefs.getString(SOULSEEK_PASSWORD, "").orEmpty(),
            crossfadeSeconds = prefs.getInt(CROSSFADE, 0),
            tracksAhead = prefs.getInt(TRACKS_AHEAD, DEFAULT_TRACKS_AHEAD),
        )

    fun save(settings: UserSettings) {
        prefs.edit {
            // RuTracker is no longer a source: do not keep its password on the device.
            remove("rutracker_login")
            remove("rutracker_password")
            putString(PROXY_HOST, settings.proxyHost)
            putString(PROXY_PORT, settings.proxyPort)
            putString(PROXY_USER, settings.proxyUser)
            putString(PROXY_PASSWORD, settings.proxyPassword)
            putString(PROXY_TYPE, settings.proxyType.name)
            putBoolean(SEEDING, settings.seeding)
            putBoolean(CACHE_DOWNLOADED, settings.cacheDownloaded)
            putBoolean(CACHE_PLAYED, settings.cachePlayed)
            putString(CACHE_LIMIT_GB, settings.cacheLimitGb)
            putString(SOULSEEK_LOGIN, settings.soulseekLogin)
            putString(SOULSEEK_PASSWORD, settings.soulseekPassword)
            putInt(CROSSFADE, settings.crossfadeSeconds)
            putInt(TRACKS_AHEAD, settings.tracksAhead)
        }
    }

    fun lastPlayed(): LastPlayed? {
        val hash = prefs.getString(LAST_HASH, null) ?: return null
        return LastPlayed(hash, prefs.getInt(LAST_FILE, 0), prefs.getLong(LAST_POSITION, 0L))
    }

    fun saveLastPlayed(last: LastPlayed) {
        prefs.edit {
            putString(LAST_HASH, last.hash)
            putInt(LAST_FILE, last.fileIndex)
            putLong(LAST_POSITION, last.positionMs)
        }
    }

    /** How much each torrent was used, by infohash: what the cache limit deletes last. */
    var uses: Map<String, Use>
        get() {
            val json = JSONObject(prefs.getString(USES, "{}").orEmpty())
            return json.keys().asSequence().associateWith {
                json.getJSONArray(it).let { use -> Use(use.getDouble(0), use.getLong(1)) }
            }
        }
        set(value) {
            val json = JSONObject(value.mapValues { (_, use) -> JSONArray().put(use.score).put(use.atMs) })
            prefs.edit { putString(USES, json.toString()) }
        }

    /** The cache key ([io.github.ilevs.peerlude.library.albumKey]) each catalog album last showed from, by album id. */
    var albumKeys: Map<String, String>
        get() {
            val json = JSONObject(prefs.getString(ALBUM_KEYS, "{}").orEmpty())
            return json.keys().asSequence().associateWith(json::getString)
        }
        set(value) {
            prefs.edit { putString(ALBUM_KEYS, JSONObject(value).toString()) }
        }

    // shortcut: one entry per distinct track ever played, never trimmed (about 60 bytes each); trim it to the
    // .torrent cache if it reaches tens of thousands.

    /** Torrent tracks the user listened to, as media URIs: [keepFile] tells them from the rest. */
    var played: Set<String>
        get() = prefs.getStringSet(PLAYED, null).orEmpty()
        set(value) = prefs.edit { putStringSet(PLAYED, value) }

    /** Torrent tracks that finished downloading, as media URIs; ones deleted since go when the list is shown. */
    var done: Set<String>
        get() = prefs.getStringSet(DONE, null).orEmpty()
        set(value) = prefs.edit { putStringSet(DONE, value) }

    /** The listening history: played albums with their releases, newest first. */
    fun library(): List<SavedAlbum> = parseLibrary(prefs.getString(LIBRARY, "[]").orEmpty())

    fun addToLibrary(saved: SavedAlbum) {
        val history = listOf(saved) + library().filterNot { it.album.id == saved.album.id }
        val library = trimHistory(history, liked().map { it.id }.toSet())
        prefs.edit { putString(LIBRARY, JSONArray(library.map { it.toJson() }).toString()) }
        stampArtist(saved.album.artist)
    }

    /** "Мои альбомы": the albums the user liked, newest first. */
    fun liked(): List<Album> = parseAlbums(prefs.getString(LIKED, "[]").orEmpty())

    fun setLiked(
        album: Album,
        liked: Boolean,
    ) {
        val albums = withLike(liked(), album, liked, Album::id)
        prefs.edit { putString(LIKED, JSONArray(albums.map { it.toJson() }).toString()) }
        if (liked) stampArtist(album.artist)
    }

    /** The library's «Треки»: the tracks the user liked, newest first. */
    fun likedTracks(): List<LikedTrack> = parseTracks(prefs.getString(LIKED_TRACKS, "[]").orEmpty())

    fun setLiked(
        track: LikedTrack,
        liked: Boolean,
    ) {
        val others = likedTracks().filterNot { it.key == track.key }
        val tracks = if (liked) listOf(track) + others else others
        prefs.edit { putString(LIKED_TRACKS, JSONArray(tracks.map { it.toJson() }).toString()) }
        if (liked) stampArtist(track.album.artist)
    }

    /** When each artist last came into the library (liked, or an album or track of theirs liked or played), by name. */
    fun artistsAdded(): Map<String, Long> {
        val json = JSONObject(prefs.getString(ARTISTS_ADDED, "{}").orEmpty())
        return json.keys().asSequence().associateWith { json.getLong(it) }
    }

    fun stampArtist(name: String) {
        val json = JSONObject(prefs.getString(ARTISTS_ADDED, "{}").orEmpty()).put(name, System.currentTimeMillis())
        prefs.edit { putString(ARTISTS_ADDED, json.toString()) }
    }

    /** "Любимые исполнители", newest first: each one by an album of theirs, for the name and the cover. */
    var likedArtists: List<Album>
        get() = parseAlbums(prefs.getString(LIKED_ARTISTS, "[]").orEmpty())
        set(value) = prefs.edit { putString(LIKED_ARTISTS, JSONArray(value.map { it.toJson() }).toString()) }

    private companion object {
        const val PROXY_HOST = "proxy_host"
        const val PROXY_PORT = "proxy_port"
        const val PROXY_USER = "proxy_user"
        const val PROXY_PASSWORD = "proxy_password"
        const val PROXY_TYPE = "proxy_type"
        const val LAST_HASH = "last_hash"
        const val LAST_FILE = "last_file"
        const val LAST_POSITION = "last_position"
        const val LIBRARY = "library"
        const val LIKED = "liked"
        const val LIKED_ARTISTS = "liked_artists"
        const val LIKED_TRACKS = "liked_tracks"
        const val ARTISTS_ADDED = "artists_added"
        const val SEEDING = "seeding"
        const val CACHE_DOWNLOADED = "cache_downloaded"
        const val CACHE_PLAYED = "cache_played"
        const val PLAYED = "played"
        const val DONE = "done"
        const val CACHE_LIMIT_GB = "cache_limit_gb"
        const val USES = "uses"
        const val ALBUM_KEYS = "album_keys"
        const val SOULSEEK_LOGIN = "soulseek_login"
        const val SOULSEEK_PASSWORD = "soulseek_password"
        const val CROSSFADE = "crossfade_seconds"
        const val TRACKS_AHEAD = "tracks_ahead"
    }
}
