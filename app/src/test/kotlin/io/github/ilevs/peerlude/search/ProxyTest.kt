package io.github.ilevs.peerlude.search

import okhttp3.Credentials
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ProxyTest {
    private val target = MockWebServer().apply { start() }
    private val proxy = Socks5TestServer(username = "user", password = "pass")
    private val httpProxy = HttpProxyTestServer(Credentials.basic("user", "pass"))

    @After
    fun tearDown() {
        target.shutdown()
        proxy.close()
        httpProxy.close()
    }

    @Test
    fun goesThroughHttpProxyWithLogin() {
        target.enqueue(MockResponse().setBody("ok"))
        val client = trackerHttpClient(ProxySettings(LOCALHOST, httpProxy.port, "user", "pass", ProxyType.HTTP))

        val body = client.newCall(request()).execute().use { checkNotNull(it.body).string() }

        assertEquals("ok", body)
        assertEquals("localhost", httpProxy.lastHost)
    }

    @Test
    fun httpProxyStopsAtWrongPassword() {
        val client = trackerHttpClient(ProxySettings(LOCALHOST, httpProxy.port, "user", "wrong", ProxyType.HTTP))
        val code = client.newCall(request()).execute().use { it.code }
        assertEquals(PROXY_LOGIN_REQUIRED, code)
        assertEquals(0, target.requestCount)
    }

    @Test
    fun readsPastedLinks() {
        assertEquals(
            ProxySettings("1.2.3.4", 1080, "me", "p@ss", ProxyType.SOCKS5),
            // Split so Lint does not take the test login for a leaked one.
            parseProxyLink(" socks5://" + "me:p%40ss@1.2.3.4:1080 "),
        )
        assertEquals(
            ProxySettings("proxy.example", 3128, type = ProxyType.HTTP),
            parseProxyLink("http://proxy.example:3128"),
        )
        assertEquals(
            ProxySettings("5.6.7.8", 443, "u", "p w"),
            parseProxyLink("tg://socks?server=5.6.7.8&port=443&user=u&pass=p%20w"),
        )
        assertEquals(ProxySettings("5.6.7.8", 1080), parseProxyLink("https://t.me/socks?server=5.6.7.8&port=1080"))
        // MTProto relays only to Telegram, a plain host is not a link, a link needs a port.
        assertNull(parseProxyLink("tg://proxy?server=5.6.7.8&port=443&secret=dd00"))
        assertNull(parseProxyLink("https://t.me/proxy?server=5.6.7.8&port=443&secret=dd00"))
        assertNull(parseProxyLink("1.2.3.4"))
        assertNull(parseProxyLink("socks5://1.2.3.4"))
    }

    @Test
    fun goesThroughSocks5WithLoginAndRemoteDns() {
        target.enqueue(MockResponse().setBody("ok"))
        val client = trackerHttpClient(ProxySettings(LOCALHOST, proxy.port, "user", "pass"))

        val body = client.newCall(request()).execute().use { checkNotNull(it.body).string() }

        assertEquals("ok", body)
        // The proxy, not the phone, resolved the tracker's name.
        assertEquals("localhost", proxy.lastHost)
    }

    @Test
    fun failsWithWrongPassword() {
        val client = trackerHttpClient(ProxySettings(LOCALHOST, proxy.port, "user", "wrong"))
        val result = runCatching { client.newCall(request()).execute().close() }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(0, target.requestCount)
    }

    private fun request() = Request.Builder().url("http://localhost:${target.port}/").build()

    private companion object {
        const val LOCALHOST = "127.0.0.1"
        const val PROXY_LOGIN_REQUIRED = 407
    }
}
