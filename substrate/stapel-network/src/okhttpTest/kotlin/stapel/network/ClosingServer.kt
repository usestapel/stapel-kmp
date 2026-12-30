package stapel.network

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** How [ClosingServer] ends a kept-alive connection. */
internal enum class CloseBy {
    /** An orderly close after the idle time: the client's kernel has the FIN before the next request. */
    Fin,

    /** The same, with a reset instead of a FIN. */
    Rst,

    /** The close meets the next request on the wire: its bytes arrive and nobody reads them. */
    Race,

    /** The next request is read whole, then the connection closes without an answer. */
    AfterRequest,
}

/**
 * An HTTP/1.1 server that keeps a connection for [idleMillis] after an answer and then closes it as [closeBy]
 * says. The first [warm] requests are answered together, so they need [warm] connections; a connection opened
 * after them is ordinary. [reached] holds the later requests the server read whole.
 */
internal class ClosingServer(private val warm: Int, private val closeBy: CloseBy, private val idleMillis: Int = 300) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val together = CountDownLatch(warm)
    private val closed = CountDownLatch(warm)
    val connections = AtomicInteger()
    val reached = CopyOnWriteArrayList<String>()
    val base: String get() = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                val doomed = connections.incrementAndGet() <= warm
                thread(isDaemon = true) {
                    try {
                        client.use { serve(it, doomed) }
                    } catch (_: IOException) {
                        // The client hung up.
                    }
                }
            }
        }
    }

    private fun serve(client: Socket, doomed: Boolean) {
        client.tcpNoDelay = true
        if (!doomed) {
            while (true) {
                reached += readRequest(client) ?: return
                answer(client)
            }
        }
        readRequest(client) ?: return
        together.countDown()
        together.await(5, TimeUnit.SECONDS)
        answer(client)
        when (closeBy) {
            CloseBy.Fin, CloseBy.Rst -> {
                client.soTimeout = idleMillis
                try {
                    while (true) {
                        reached += readRequest(client) ?: return
                        answer(client)
                    }
                } catch (_: SocketTimeoutException) {
                    if (closeBy == CloseBy.Rst) client.setSoLinger(true, 0)
                }
                client.close()
                closed.countDown()
            }
            // One byte read, the rest unread: the kernel answers the close with a reset.
            CloseBy.Race -> client.getInputStream().read()
            CloseBy.AfterRequest -> readRequest(client)?.let { reached += it }
        }
    }

    private fun readRequest(client: Socket): String? {
        val input = client.getInputStream()
        fun line(): String? {
            val text = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) return null
                if (c == '\n'.code) return text.toString().trimEnd('\r')
                text.append(c.toChar())
            }
        }
        val first = line() ?: return null
        var length = 0
        while (true) {
            val header = line() ?: return null
            if (header.isEmpty()) break
            if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
        }
        repeat(length) { input.read() }
        return first.substringBeforeLast(' ')
    }

    private fun answer(client: Socket) {
        client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 10\r\n\r\n{\"id\":\"1\"}".toByteArray())
        client.getOutputStream().flush()
    }

    /** Returns when every warm connection is closed and the close had time to arrive. */
    fun awaitIdleClose() {
        if (closeBy == CloseBy.Fin || closeBy == CloseBy.Rst) check(closed.await(10, TimeUnit.SECONDS)) { "connections still open" }
        Thread.sleep(100)
    }

    override fun close() = socket.close()
}
