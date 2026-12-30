package stapel.network

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readByte
import io.ktor.utils.io.readLine
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What `NSURLSession` does with a kept connection the server has closed. */
class KeptConnectionsIosTest {
    private enum class CloseBy { Idle, Race, AfterRequest }

    private class Server(private val warm: Int, private val closeBy: CloseBy, private val scope: CoroutineScope) {
        private val selector = SelectorManager(Dispatchers.Default)
        private lateinit var socket: ServerSocket
        private val lock = Mutex()
        private val together = CompletableDeferred<Unit>()
        private var asked = 0
        var connections = 0
        val reached = mutableListOf<String>()
        val base get() = "http://127.0.0.1:${(socket.localAddress as InetSocketAddress).port}"

        suspend fun start(): Server {
            socket = aSocket(selector).tcp().bind("127.0.0.1", 0)
            scope.launch {
                while (true) {
                    val client = socket.accept()
                    val doomed = lock.withLock { ++connections <= warm }
                    launch {
                        try {
                            serve(client, doomed)
                        } catch (_: kotlinx.io.IOException) {
                            // The client hung up.
                        } finally {
                            client.close()
                        }
                    }
                }
            }
            return this
        }

        private suspend fun serve(client: Socket, doomed: Boolean) {
            val input = client.openReadChannel()
            val output = client.openWriteChannel(autoFlush = true)
            suspend fun answer() = output.writeStringUtf8("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}")
            if (!doomed) {
                while (true) {
                    val request = readRequest(input) ?: return
                    lock.withLock { reached += request }
                    answer()
                }
            }
            readRequest(input) ?: return
            if (lock.withLock { ++asked } == warm) together.complete(Unit)
            together.await()
            answer()
            when (closeBy) {
                CloseBy.Idle -> delay(300)
                CloseBy.Race -> input.readByte()
                CloseBy.AfterRequest -> readRequest(input)?.let { r -> lock.withLock { reached += r } }
            }
        }

        private suspend fun readRequest(input: ByteReadChannel): String? {
            val first = input.readLine() ?: return null
            var length = 0
            while (true) {
                val header = input.readLine() ?: return null
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
            }
            repeat(length) { input.readByte() }
            return first.substringBeforeLast(' ')
        }

        /** The loops end first: a wait on a selector that is closed under it fails, and nobody would catch that. */
        suspend fun stop() {
            withContext(NonCancellable) { scope.coroutineContext.job.cancelAndJoin() }
            socket.close()
            selector.close()
        }
    }

    /** One request after the server closed (or is about to close) [kept] connections: what came of it and what the server read. */
    private suspend fun after(kept: Int, closeBy: CloseBy, method: String): Pair<WireOutcome, List<String>> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val server = Server(kept, closeBy, scope).start()
        try {
            return platformTestTransport().use { transport ->
                coroutineScope { (1..kept).map { async { transport.send(WireRequest("GET", "${server.base}/warm", emptyList())) } }.awaitAll() }
                delay(800)
                val body = if (method == "POST") WireBody.Bytes("{}".encodeToByteArray(), "application/json") else WireBody.Empty
                withTimeout(20_000) { transport.send(WireRequest(method, "${server.base}/api", emptyList(), body)) } to server.reached.toList()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun aConnectionClosedWhileIdleIsNotUsed() = runBlocking(Dispatchers.Default) {
        for (method in listOf("GET", "POST")) for (kept in 1..4) {
            val (outcome, reached) = after(kept, CloseBy.Idle, method)
            assertEquals(200, assertIs<WireOutcome.Response>(outcome, "$method, $kept kept").status)
            assertEquals(listOf("$method /api"), reached, "$kept kept")
        }
    }

    /** The system repeats a read by itself, below this library's own attempts. */
    @Test
    fun aReadLostToTheCloseIsRepeatedByTheSystem() = runBlocking(Dispatchers.Default) {
        for (closeBy in listOf(CloseBy.Race, CloseBy.AfterRequest)) for (kept in 1..4) {
            assertIs<WireOutcome.Response>(after(kept, closeBy, "GET").first, "$closeBy, $kept kept")
        }
    }

    @Test
    fun aWriteLostToTheCloseIsAnErrorAndNeverADouble() = runBlocking(Dispatchers.Default) {
        for (closeBy in listOf(CloseBy.Race, CloseBy.AfterRequest)) for (kept in 1..4) {
            val (outcome, reached) = after(kept, closeBy, "POST")
            assertTrue(assertIs<WireOutcome.Failure>(outcome, "$closeBy, $kept kept").requestSent)
            assertEquals(if (closeBy == CloseBy.AfterRequest) 1 else 0, reached.size, "$closeBy, $kept kept: arrivals")
        }
    }
}
