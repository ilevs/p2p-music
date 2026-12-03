package io.github.ilevs.peerlude.search

import io.github.ilevs.peerlude.useEnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException

class AllSourcesTest {
    init {
        useEnglishTexts()
    }

    private class FakeSource(
        override val name: String,
        private val results: () -> List<SearchResult>,
    ) : TorrentSource {
        override fun search(query: String) = results()

        override fun torrentFile(result: SearchResult) = name.toByteArray()
    }

    private val found = SearchResult("1", "Кино", "", 0, 5, 0)
    private val working = FakeSource("Rutor") { listOf(found) }
    private val blocked = FakeSource("RuTracker") { throw IOException("Cloudflare") }

    @Test
    fun skipsAFailingSourceAndTagsResults() {
        val results = AllSources(listOf(blocked, working)).search("Кино")
        assertEquals(listOf(found.copy(source = "Rutor")), results)
    }

    @Test
    fun listsAResultOnce() {
        val twice = FakeSource("Knaben") { listOf(found, found) }
        assertEquals(listOf(found.copy(source = "Knaben")), AllSources(listOf(twice)).search("Кино"))
    }

    @Test
    fun reportsTheErrorWhenNothingIsFound() {
        val empty = FakeSource("Rutor") { emptyList() }
        val error = assertThrows(IOException::class.java) { AllSources(listOf(blocked, empty)).search("Кино") }
        assertEquals("RuTracker: Cloudflare; Rutor: nothing found", error.message)
    }

    @Test
    fun asksTheFallbackOnlyWhenTheOthersFindNothing() {
        var asked = 0
        val fallback = FakeSource("Knaben") { listOf(found).also { asked++ } }
        assertEquals(listOf(found.copy(source = "Rutor")), AllSources(listOf(working), listOf(fallback)).search("Кино"))
        assertEquals(0, asked)
        val sources = AllSources(listOf(blocked), listOf(fallback))
        assertEquals(listOf(found.copy(source = "Knaben")), sources.search("Кино"))
        assertEquals("Knaben", String(sources.torrentFile(found.copy(source = "Knaben"))))
    }

    @Test
    fun doesNotWaitForASlowFallbackOnceAnotherFoundSomething() {
        val slow = FakeSource("Silent") { Thread.sleep(SLOW_MS).let { emptyList() } }
        val fallback = FakeSource("Knaben") { listOf(found) }
        val start = System.currentTimeMillis()
        val results = AllSources(listOf(blocked), listOf(slow, fallback)).search("Кино")
        assertEquals(listOf(found.copy(source = "Knaben")), results)
        assertTrue(System.currentTimeMillis() - start < SLOW_MS)
    }

    @Test
    fun downloadsFromTheSourceThatFoundTheResult() {
        val sources = AllSources(listOf(blocked, working))
        assertEquals("Rutor", String(sources.torrentFile(found.copy(source = "Rutor"))))
        assertEquals("RuTracker, Rutor", sources.name)
    }

    @Test
    fun namesTheSourceWhenTheTorrentDoesNotDownload() {
        val slow =
            object : TorrentSource {
                override val name = "Rutor"

                override fun search(query: String) = listOf(found)

                override fun torrentFile(result: SearchResult): ByteArray = throw InterruptedIOException("timeout")
            }
        val error =
            assertThrows(IOException::class.java) { AllSources(listOf(slow)).torrentFile(found.copy(source = "Rutor")) }
        assertEquals("Rutor: .torrent didn’t download: timeout", error.message)
    }

    private companion object {
        const val SLOW_MS = FALLBACK_GRACE_MS * 3
    }
}
