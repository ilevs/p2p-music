package io.github.ilevs.peerlude.search

import okhttp3.Credentials
import okhttp3.OkHttpClient
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

private const val TIMEOUT_SECONDS = 30L
private const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

/** How the app talks to the proxy. */
enum class ProxyType { SOCKS5, HTTP }

/** Proxy for tracker requests, e.g. to reach trackers blocked in the country. */
data class ProxySettings(
    val host: String,
    val port: Int,
    val username: String = "",
    val password: String = "",
    val type: ProxyType = ProxyType.SOCKS5,
)

/**
 * The proxy in a pasted link: socks5://user:pass@host:port, http://…, or Telegram's SOCKS5 share links
 * tg://socks?server=…&port=… and https://t.me/socks?…. Null for anything else, MTProto links included:
 * an MTProto proxy relays only to Telegram's servers, so it cannot reach a tracker.
 */
fun parseProxyLink(link: String): ProxySettings? {
    val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    val isTgLink = scheme == "tg" && uri.authority == "socks"
    val isWebLink = scheme == "https" && uri.host in setOf("t.me", "telegram.me") && uri.path == "/socks"
    return if (isTgLink || isWebLink) telegramLink(uri) else urlLink(uri)
}

private fun telegramLink(uri: URI): ProxySettings? {
    val query =
        uri.rawQuery.orEmpty().split('&').associate {
            val (key, value) = (it.split('=', limit = 2) + "").take(2)
            key to URLDecoder.decode(value, "UTF-8")
        }
    val port = query["port"]?.toIntOrNull()?.takeIf { it in VALID_PORTS }
    val server = query["server"]
    return if (server.isNullOrBlank() || port == null) {
        null
    } else {
        ProxySettings(server, port, query["user"].orEmpty(), query["pass"].orEmpty())
    }
}

private fun urlLink(uri: URI): ProxySettings? {
    val type =
        when (uri.scheme?.lowercase()) {
            "socks5", "socks5h", "socks" -> ProxyType.SOCKS5
            "http" -> ProxyType.HTTP
            else -> null
        }
    val host = uri.host
    val (user, password) = (uri.userInfo?.split(':', limit = 2).orEmpty() + listOf("", "")).take(2)
    return if (type == null || host == null || uri.port !in VALID_PORTS) {
        null
    } else {
        ProxySettings(host.removeSurrounding("[", "]"), uri.port, user, password, type)
    }
}

private val VALID_PORTS = 1..65_535

/**
 * HTTP client for trackers, optionally through a proxy. The proxy resolves host names,
 * so blocked domains work even when local DNS lies about them.
 */
fun trackerHttpClient(proxy: ProxySettings?): OkHttpClient {
    val builder =
        OkHttpClient
            .Builder()
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            // Sites behind Cloudflare turn away a client that names itself as a library.
            .addInterceptor { chain ->
                val request =
                    chain
                        .request()
                        .newBuilder()
                        .header("User-Agent", BROWSER_USER_AGENT)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                        .build()
                chain.proceed(request)
            }
    val address = proxy?.let { InetSocketAddress.createUnresolved(it.host, it.port) }
    when (proxy?.type) {
        ProxyType.SOCKS5 -> {
            builder.proxy(Proxy(Proxy.Type.SOCKS, address))
            // shortcut: the platform SOCKS client takes credentials only from the global Authenticator;
            // fine while the app has one proxy, revisit if it ever needs several.
            Authenticator.setDefault(SocksAuthenticator(proxy))
        }

        ProxyType.HTTP -> {
            builder.proxy(Proxy(Proxy.Type.HTTP, address))
            val credentials = Credentials.basic(proxy.username, proxy.password)
            builder.proxyAuthenticator { _, response ->
                // A second 407 means the login is wrong: give up instead of asking forever.
                val asked = response.request.header(PROXY_AUTHORIZATION) != null
                if (proxy.username.isEmpty() || asked) {
                    null
                } else {
                    response.request
                        .newBuilder()
                        .header(PROXY_AUTHORIZATION, credentials)
                        .build()
                }
            }
        }

        null -> {}
    }
    return builder.build()
}

private const val PROXY_AUTHORIZATION = "Proxy-Authorization"

private class SocksAuthenticator(
    private val proxy: ProxySettings,
) : Authenticator() {
    override fun getPasswordAuthentication(): PasswordAuthentication? =
        if (requestingHost == proxy.host && requestingPort == proxy.port && proxy.username.isNotEmpty()) {
            PasswordAuthentication(proxy.username, proxy.password.toCharArray())
        } else {
            null
        }
}

// A bencoded .torrent is a dictionary that starts with its "announce" or "info" key.
internal fun isTorrentFile(bytes: ByteArray): Boolean = bytes.isNotEmpty() && bytes[0] == 'd'.code.toByte()
