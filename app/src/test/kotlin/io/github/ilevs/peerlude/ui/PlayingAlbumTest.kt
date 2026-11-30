package io.github.ilevs.peerlude.ui

import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogState
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayingAlbumTest {
    // ilia's report of 2026-11-30: a vibe track from Soulseek showed no artist, its album being in no list.
    @Test
    fun anAlbumOpenedOutsideTheListsStillNamesItsArtist() {
        val vibe = Album("deezer:1", "Корми демонов по расписанию", "Artist", "2024")
        val state = CatalogState(opened = listOf(vibe))
        assertEquals("Artist", state.album("deezer:1")?.artist)
    }
}
