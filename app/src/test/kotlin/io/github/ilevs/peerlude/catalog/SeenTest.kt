package io.github.ilevs.peerlude.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeenTest {
    @Test
    fun matchesWordsBeingTyped() {
        assertTrue(typed("кин гру", "Кино Группа крови"))
        assertTrue(typed("radiohead ai", "Radiohead Airbag OK Computer"))
        assertTrue(typed("ЗЕМФИРА", "Земфира Искала"))
        assertFalse(typed("ино", "Кино Группа крови"))
        assertFalse(typed("кино звезда", "Кино Группа крови"))
        assertFalse(typed("  ", "Кино Группа крови"))
    }

    @Test
    fun readsAlbumsAndTracksBack() {
        val json =
            """
            [{"track": "",
              "album": {"id": "deezer:1", "title": "OK Computer", "artist": "Radiohead", "year": ""}},
             {"track": "Airbag",
              "album": {"id": "deezer:1", "title": "OK Computer", "artist": "Radiohead", "year": ""}}]
            """.trimIndent()
        val album = Album("deezer:1", "OK Computer", "Radiohead", "")
        assertEquals(listOf(FoundTrack("", album), FoundTrack("Airbag", album)), parseSeen(json))
    }
}
