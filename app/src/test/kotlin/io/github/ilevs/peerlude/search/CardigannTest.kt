package io.github.ilevs.peerlude.search

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CardigannTest {
    private val server = MockWebServer().apply { start() }
    private val client = trackerHttpClient(proxy = null)

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun everyBundledDefinitionLoadsAndBuildsItsSearch() {
        val definitions = File("src/main/assets/cardigann").listFiles { file -> file.extension == "yml" }.orEmpty()
        assertTrue(definitions.isNotEmpty())
        for (file in definitions) {
            server.enqueue(MockResponse().setBody(if ("type: json" in file.readText()) "{}" else "<html></html>"))
            val tracker = Cardigann(file::readText, { client }, server.url("/"))
            assertTrue(file.name, tracker.name.isNotBlank())
            // An answer without releases is no result, not an error; a site address in the path is not this server.
            if ("path: \"https://" !in
                file.readText()
            ) {
                assertEquals(file.name, emptyList<SearchResult>(), tracker.search("Кино"))
            }
        }
    }

    @Test
    fun keepsTheMusicRowsOfAPageAndFindsTheMagnetOnTheReleasePage() {
        val tracker =
            Cardigann({ File("src/main/assets/cardigann/limetorrents.yml").readText() }, { client }, server.url("/"))
        server.enqueue(MockResponse().setBody(LIME_SEARCH))
        server.enqueue(MockResponse().setBody(LIME_RELEASE))

        val results = tracker.search("Pink Floyd")

        assertEquals("/search/all/Pink+Floyd/date/1/", server.takeRequest().path)
        val release = server.url("/Pink-Floyd-The-Dark-Side-of-the-Moon-FLAC-torrent-123.html").toString()
        assertEquals(
            listOf(
                SearchResult(
                    release,
                    "Pink Floyd The Dark Side of the Moon FLAC",
                    "LimeTorrents",
                    471_859_200L,
                    1_234,
                    56,
                ),
            ),
            results,
        )
        assertEquals("magnet:?xt=urn:btih:abc", tracker.magnet(results[0]))
        assertEquals("/Pink-Floyd-The-Dark-Side-of-the-Moon-FLAC-torrent-123.html", server.takeRequest().path)
    }

    @Test
    fun readsAJsonAnswerAndMakesMagnetsOfHashes() {
        val tracker = Cardigann({ JSON_DEFINITION }, { client }, server.url("/"))
        server.enqueue(MockResponse().setBody(JSON_ANSWER))

        val results = tracker.search("Кино: Группа крови")

        assertEquals(
            "/api/q.php?q=%D0%9A%D0%B8%D0%BD%D0%BE+%D0%93%D1%80%D1%83%D0%BF%D0%BF%D0%B0+" +
                "%D0%BA%D1%80%D0%BE%D0%B2%D0%B8&cat=101%2C104",
            server.takeRequest().path,
        )
        assertEquals(1, results.size)
        assertEquals("Кино - Группа крови", results[0].title)
        assertEquals(2_000_000L, results[0].sizeBytes)
        assertEquals(7, results[0].seeds)
        assertTrue(results[0].magnet, results[0].magnet.startsWith("magnet:?xt=urn:btih:ABCDEF&dn="))
        assertThrows(Exception::class.java) { tracker.torrentFile(results[0]) }
    }

    @Test
    fun refusesADefinitionWithALogin() {
        val login = JSON_DEFINITION.replace("type: public", "type: private")
        assertThrows(IllegalArgumentException::class.java) { Cardigann({ login }, { client }).name }
    }

    @Test
    fun expandsGoTemplates() {
        val vars =
            mapOf("Keywords" to "a b", "Config.sort" to "", "Categories" to listOf("1", "2"), "Config.on" to true)
        val expand = { template: String -> expandTemplate(template, vars::get) }
        assertEquals("q=a b", expand("q={{ .Keywords }}"))
        assertEquals("new", expand("{{ if .Config.sort }}{{ .Config.sort }}{{ else }}new{{ end }}"))
        assertEquals(":c:1:c:2", expand("{{ range .Categories }}:c:{{.}}{{end}}"))
        assertEquals("1 OR 2", expand("{{ join .Categories \" OR \" }}"))
        assertEquals("a b", expand("{{ or .Config.sort .Keywords }}"))
        assertEquals("yes", expand("{{ if and .Config.on .Keywords }}yes{{ else }}no{{ end }}"))
        assertEquals("a+b", expand("{{ re_replace .Keywords \" \" \"+\" }}"))
        assertEquals("two", expand("{{ if .Config.sort }}one{{ else if .Keywords }}two{{ else }}three{{ end }}"))
        assertEquals("a%20b", expandTemplate("{{ .Keywords }}", vars::get) { it.replace(" ", "%20") })
    }

    @Test
    fun filtersKeepCyrillicAsLetters() {
        val filters = listOf(mapOf("name" to "re_replace", "args" to listOf("\\W+", " ")), mapOf("name" to "trim"))
        assertEquals("Кино Группа крови", applyFilters("Кино: Группа крови!", filters) { it })
        assertEquals("x", applyFilters("a/x", listOf(mapOf("name" to "split", "args" to listOf("/", -1)))) { it })
        assertEquals("42", applyFilters("id 42", listOf(mapOf("name" to "regexp", "args" to "(\\d+)"))) { it })
    }

    @Test
    fun readsSizesAndCounts() {
        assertEquals(471_859_200L, cardigannSize("450 MB"))
        assertEquals(1_503_238_553L, cardigannSize("1,4 GiB"))
        assertEquals(1_288_490_188L, cardigannSize("1.2GB"))
        assertEquals(123_456L, cardigannSize("123456"))
        assertEquals(1_234, cardigannCount("1,234"))
    }

    private companion object {
        const val LIME_SEARCH =
            """<table class="table2"><tbody>
            <tr bgcolor="#F4F4F4"><td><div class="tt-name">
              <a href="/Pink-Floyd-The-Dark-Side-of-the-Moon-FLAC-torrent-123.html">x</a></div></td>
              <td>2 days ago - in Music</td><td>450 MB</td><td class="tdseed">1,234</td><td class="tdleech">56</td></tr>
            <tr bgcolor="#FFFFFF"><td><div class="tt-name">
              <a href="/Pink-Floyd-The-Wall-1982-torrent-124.html">x</a></div></td>
              <td>1 year ago - in Movies</td><td>1.4 GB</td><td class="tdseed">10</td><td class="tdleech">1</td></tr>
            </tbody></table>"""

        const val LIME_RELEASE =
            """<a class="csprite_dltorrent" href="magnet:?xt=urn:btih:abc">Magnet</a>
            <a class="csprite_dltorrent" href="http://itorrents.org/torrent/ABC.torrent">Torrent</a>"""

        const val JSON_DEFINITION =
            """
id: test
name: Test
type: public
links:
  - https://example.org/
caps:
  categorymappings:
    - {id: 101, cat: Audio, desc: Music}
    - {id: 104, cat: Audio/Lossless, desc: FLAC}
    - {id: 201, cat: Movies, desc: Movies}
search:
  paths:
    - path: "api/q.php?q={{ .Keywords }}&cat={{ join .Categories \",\" }}"
      response:
        type: json
  keywordsfilters:
    - name: re_replace
      args: ["\\W+", " "]
    - name: trim
  rows:
    selector: $
  fields:
    category:
      selector: category
    title:
      selector: name
    infohash:
      selector: info_hash
    size:
      selector: size
    seeders:
      selector: seeders
    leechers:
      selector: leechers
"""

        const val JSON_ANSWER =
            """[{"name": "Кино - Группа крови", "info_hash": "ABCDEF", "category": "104",
              "size": "2000000",
              "seeders": "7", "leechers": "1"},
             {"name": "Игла", "info_hash": "123456", "category": "201", "size": "9", "seeders": "1",
              "leechers": "0"}]"""
    }
}

/** The app's bundled Cardigann trackers, for the live tests. */
internal fun bundledTrackers(client: OkHttpClient): List<TorrentSource> =
    File("src/main/assets/cardigann")
        .listFiles { file -> file.extension == "yml" }
        .orEmpty()
        .sorted()
        .map { file -> Cardigann(file::readText, { client }) }
