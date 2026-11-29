package io.github.ilevs.peerlude.search

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import kotlin.concurrent.thread

/** Minimal HTTP proxy for tests: CONNECT tunnels and plain absolute-URI requests, Basic login. */
class HttpProxyTestServer(
    private val authorization: String,
) : Closeable {
    private val server = ServerSocket(0, BACKLOG, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort

    @Volatile
    var lastHost: String? = null
        private set

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { client.use(::serve) }
            }
        }
    }

    override fun close() = server.close()

    private fun serve(client: Socket) {
        val input = BufferedInputStream(client.getInputStream())
        val output = client.getOutputStream()
        val head = generateSequence { input.line() }.takeWhile { it.isNotEmpty() }.toList()
        if (head.isEmpty()) return
        if ("Proxy-Authorization: $authorization" !in head) {
            output.write(LOGIN_REQUIRED.toByteArray())
            return
        }
        val (method, target) = head.first().split(' ')
        val isTunnel = method == "CONNECT"
        val uri = URI(if (isTunnel) "//$target" else target)
        lastHost = uri.host
        Socket(uri.host, uri.port).use { upstream ->
            if (isTunnel) {
                output.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
            } else {
                upstream.getOutputStream().write((head.joinToString("\r\n") + "\r\n\r\n").toByteArray())
            }
            val toUpstream = thread(isDaemon = true) { pipe(input, upstream.getOutputStream()) }
            pipe(upstream.getInputStream(), output)
            toUpstream.join()
        }
    }

    // An empty line ends the head; a closed stream reads as one too.
    private fun InputStream.line(): String {
        val bytes = generateSequence { read().takeIf { it >= 0 } }.takeWhile { it != '\n'.code }
        return String(bytes.map { it.toByte() }.toList().toByteArray()).trimEnd('\r')
    }

    private fun pipe(
        from: InputStream,
        to: OutputStream,
    ) {
        try {
            from.copyTo(to)
            to.flush()
        } catch (_: IOException) {
            // One side closed the connection: the relay is over.
        }
    }

    private companion object {
        const val BACKLOG = 16
        const val LOGIN_REQUIRED =
            "HTTP/1.1 407 Login\r\nProxy-Authenticate: Basic\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"
    }
}
