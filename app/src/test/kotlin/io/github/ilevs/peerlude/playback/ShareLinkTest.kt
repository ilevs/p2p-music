package io.github.ilevs.peerlude.playback

import io.github.ilevs.peerlude.UserSettings
import io.github.ilevs.peerlude.engine.SoulseekApi
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.SoulseekFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

private const val MAGNET =
    "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Kino%20-%201988" +
        "&tr=udp%3A%2F%2Ftracker.example%3A80"

// The page older versions shared, whose links still open.
private const val PAGE = "https://ilevs.github.io/p2p-music/open/"

private val USER = UserSettings(soulseekLogin = "me")

class ShareLinkTest {
    @Test
    fun aSharedTrackComesBackFromItsPageLink() {
        val link = "$PAGE#${magnetOfFile(MAGNET, 3)}"
        assertEquals(MAGNET to 3, splitMagnetFile(requireNotNull(linkTarget(link))))
        assertEquals(MAGNET to null, splitMagnetFile(MAGNET))
    }

    @Test
    fun theAppOpensPageLinksOfAnyHostMagnetsAndSlskLinksOnly() {
        assertEquals(MAGNET, linkTarget("https://ilevs.github.io/peerlude/open/#$MAGNET"))
        assertEquals(MAGNET, linkTarget(MAGNET))
        assertEquals("slsk://anna/a/b.mp3", linkTarget("slsk://anna/a/b.mp3"))
        assertEquals(MAGNET, linkTarget("Xtal — Aphex Twin\n$PAGE#$MAGNET\n\n$MAGNET"))
        assertEquals(MAGNET, linkTarget("  ${MAGNET.replace("&", "&amp;")} "))
        assertNull(linkTarget(PAGE))
        assertNull(linkTarget("$PAGE#javascript:alert(1)"))
        assertNull(linkTarget("http://example.com/"))
    }

    @Test
    fun anSlskLinkKeepsUserAndPath() {
        val file = SoulseekFile("anna k+", "Music\\Кино\\1988 #1 & 2?\\01 Группа крови.flac", 42)
        val link = slskLink(file)
        assertEquals(
            "slsk://anna%20k%2B/Music/%D0%9A%D0%B8%D0%BD%D0%BE/1988%20%231%20%26%202%3F/" +
                "01%20%D0%93%D1%80%D1%83%D0%BF%D0%BF%D0%B0%20%D0%BA%D1%80%D0%BE%D0%B2%D0%B8.flac?size=42",
            link,
        )
        assertEquals(file, parseSlskLink(link))
        assertEquals(SoulseekFile(file.user, file.path, 0), parseSlskLink(link.substringBefore('?')))
        assertNull(parseSlskLink("slsk://anna"))
        assertNull(parseSlskLink("slsk://anna//x.mp3"))
        assertNull(parseSlskLink(MAGNET))
    }

    @Test
    fun anSlskLinkOpensItsUsersFolderWithTheSharedTrackAskedFirst() {
        val folder = "Music\\Kino\\1988 - Gruppa krovi"
        val api =
            FakeApi(
                listOf(
                    "anna\t1\t1\t0\t30\t$folder\\02 Zakroj za mnoj dver.mp3",
                    "anna\t1\t1\t0\t10\t$folder\\01 Gruppa krovi.mp3",
                    "anna\t1\t1\t0\t5\t$folder\\cover.jpg",
                    "anna\t1\t1\t0\t20\t$folder\\CD2\\01 Other.mp3",
                    "boris\t1\t1\t0\t10\t$folder\\01 Gruppa krovi.mp3",
                ).joinToString("\n"),
            )
        val engine = SoulseekEngine(Files.createTempDirectory("soulseek").toFile()) { api }
        val album = soulseekFolder(engine, USER, SoulseekFile("anna", "$folder\\02 Zakroj za mnoj dver.mp3", 0))
        assertEquals("anna" to "Gruppa krovi 1988", api.user to api.query)
        assertEquals("1988 - Gruppa krovi", album.name)
        assertEquals(listOf(10L, 30L), album.files.map { it.size })
        assertEquals(listOf("$folder\\02 Zakroj za mnoj dver.mp3", "$folder\\01 Gruppa krovi.mp3"), api.downloads)
    }

    @Test
    fun anSlskLinkFallsBackToASearchOfEveryoneWhenItsUserDoesNotAnswer() {
        val folder = "Music\\Kino\\1988 - Gruppa krovi"
        val api = FakeApi("anna\t1\t1\t0\t10\t$folder\\01 Gruppa krovi.mp3", isUserAnswering = false)
        val engine = SoulseekEngine(Files.createTempDirectory("soulseek").toFile()) { api }
        val album = soulseekFolder(engine, USER, SoulseekFile("anna", "$folder\\01 Gruppa krovi.mp3", 0))
        assertEquals("" to "Kino Gruppa krovi 1988", api.user to api.query)
        assertEquals(listOf(10L), album.files.map { it.size })
    }

    @Test(expected = IOException::class)
    fun anSlskLinkOfAnOfflineUserIsAnError() {
        val engine = SoulseekEngine(Files.createTempDirectory("soulseek").toFile()) { FakeApi("") }
        soulseekFolder(engine, USER, SoulseekFile("anna", "Music\\a\\01.mp3", 0))
    }

    @Test
    fun anSlskLinkWithItsSizePlaysItsTrackWhenNoSearchFindsTheFolder() {
        val api = FakeApi("")
        val engine = SoulseekEngine(Files.createTempDirectory("soulseek").toFile()) { api }
        val album = soulseekFolder(engine, USER, SoulseekFile("anna", "Music\\a\\01.mp3", 7))
        assertEquals(listOf(7L), album.files.map { it.size })
        assertEquals(listOf("Music\\a\\01.mp3"), api.downloads)
    }

    /** Answers every search with [lines]; downloads queue forever. */
    private class FakeApi(
        private val lines: String,
        private val isUserAnswering: Boolean = true,
    ) : SoulseekApi {
        var query = ""
        var user = ""
        val downloads = mutableListOf<String>()

        override fun login(
            username: String,
            password: String,
            shareDir: String,
            listenPort: Int,
        ): String? = null

        override fun isOnline() = true

        override fun disconnect() = Unit

        override fun search(
            query: String,
            timeoutMs: Long,
        ): String {
            this.query = query
            user = ""
            return ""
        }

        override fun searchUser(
            username: String,
            query: String,
        ) {
            user = username
            this.query = query
        }

        override fun results(query: String) = if (user.isNotEmpty() && !isUserAnswering) "" else lines

        override fun download(
            username: String,
            filename: String,
            size: Long,
            dir: String,
        ): Long {
            downloads += filename
            return downloads.size.toLong()
        }

        override fun status(id: Long) = SoulseekApi.QUEUED

        override fun cancel(id: Long) = Unit
    }
}
