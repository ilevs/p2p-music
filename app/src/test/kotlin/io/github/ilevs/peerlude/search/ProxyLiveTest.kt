package io.github.ilevs.peerlude.search

import okhttp3.Credentials
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Rutor's search over HTTPS, direct and through a proxy of each type on the runner itself: what the
 * app's proxy code adds to search time. A real proxy adds its own network on top; the sound path never
 * uses the proxy, torrent peers go direct.
 */
class ProxyLiveTest {
    @Test
    fun timesTrackerSearchThroughEachProxyType() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        Socks5TestServer("user", "pass").use { socks ->
            HttpProxyTestServer(Credentials.basic("user", "pass")).use { http ->
                val proxies =
                    mapOf(
                        "direct" to null,
                        "socks5" to ProxySettings(LOCALHOST, socks.port, "user", "pass"),
                        "http" to ProxySettings(LOCALHOST, http.port, "user", "pass", ProxyType.HTTP),
                    )
                // In turn, several rounds: the site's own speed swings more than the proxy adds.
                val times = proxies.keys.associateWith { mutableListOf<Long>() }
                repeat(RUNS) {
                    proxies.forEach { (name, proxy) ->
                        val client = trackerHttpClient(proxy)
                        val start = System.nanoTime()
                        val found = Rutor(client = { client }).search("Pink Floyd The Dark Side of the Moon")
                        times.getValue(name) += TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                        assertTrue("$name found nothing", found.isNotEmpty())
                    }
                }
                assertTrue("The HTTP proxy was not used", http.lastHost == "rutor.info")
                times.forEach { (name, ms) -> println("METRIC tracker_search_${name}_ms=${ms.sorted()[RUNS / 2]}") }
            }
        }
    }

    private companion object {
        const val LOCALHOST = "127.0.0.1"
        const val RUNS = 5
    }
}
