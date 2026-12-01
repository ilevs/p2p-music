package io.github.ilevs.peerlude

import io.github.ilevs.peerlude.catalog.Album
import org.json.JSONArray
import org.json.JSONObject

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
