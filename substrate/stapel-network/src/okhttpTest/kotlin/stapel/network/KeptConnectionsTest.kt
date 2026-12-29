package stapel.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.runtime.LogLevel
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.testing.TestClock
import stapel.wire.AuthRequirement
import stapel.wire.OperationCall
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Kept connections the server has closed, on real sockets; runs on desktop and as an Android host test. */
class KeptConnectionsTest {
    private val read = spec<Unit, Me>(auth = AuthRequirement.None, success = mapOf(200 to Me.serializer()))
    private val write = spec<Unit, Me>(id = "message_send", method = "POST", auth = AuthRequirement.None, success = mapOf(200 to Me.serializer()))

    /** The app's transport against [server]; [sends] counts the attempts. */
    private class Client(server: ClosingServer, policy: ConnectionPolicy, clock: Clock? = null, logger: StapelLogger = NoopLogger) : AutoCloseable {
        val sends = AtomicInteger()
        private val inner = okHttpTransport(CertificatePins.None, connections = policy, clock = clock)
        val api = StapelTransport(
            deps(testEnvironment("${server.base}/"), logger = logger),
            transport = object : HttpTransport by inner {
                override suspend fun send(request: WireRequest): WireOutcome {
                    sends.incrementAndGet()
                    return inner.send(request)
                }
            },
        )

        override fun close() = inner.close()
    }

    private fun onIo(block: suspend CoroutineScope.() -> Unit): Unit = runBlocking(Dispatchers.IO, block)

    private suspend fun CoroutineScope.warm(client: Client, connections: Int) {
        (1..connections).map { async { client.api.execute(read, OperationCall()) } }.awaitAll().forEach { assertIs<StapelResult.Ok<*>>(it) }
        client.sends.set(0)
    }

    @Test
    fun aReadGoesAgainOnAFreshConnectionHoweverManyKeptOnesAreClosed() = onIo {
        for (closeBy in listOf(CloseBy.Fin, CloseBy.Rst, CloseBy.Race)) for (kept in 1..4) {
            val case = "$kept kept, closed by $closeBy"
            ClosingServer(kept, closeBy).use { server ->
                Client(server, KEEP).use { client ->
                    warm(client, kept)
                    server.awaitIdleClose()
                    assertIs<StapelResult.Ok<*>>(client.api.execute(read, OperationCall()), case)
                    assertEquals(2, client.sends.get(), "$case: one lost attempt, then a fresh connection")
                    assertEquals(kept + 1, server.connections.get(), "$case: connections opened")
                    assertEquals(1, server.reached.size, "$case: requests the server read")
                }
            }
        }
    }

    @Test
    fun aWriteOnAClosedConnectionIsNotSentAgain() = onIo {
        for (closeBy in CloseBy.entries) ClosingServer(2, closeBy).use { server ->
            Client(server, KEEP).use { client ->
                warm(client, 2)
                server.awaitIdleClose()
                val failed = assertIs<StapelResult.Err<TestError>>(client.api.execute(write, OperationCall()), "$closeBy")
                assertIs<TransportFailure.ConnectionFailed>((failed.error as TestError.Transport).failure, "$closeBy")
                assertEquals(1, client.sends.get(), "$closeBy: sent once")
                assertEquals(if (closeBy == CloseBy.AfterRequest) 1 else 0, server.reached.size, "$closeBy: requests the server read")
                // The next one, asked for by the person, finds no other dead connection.
                assertIs<StapelResult.Ok<*>>(client.api.execute(write, OperationCall()), "$closeBy")
            }
        }
    }

    /**
     * Servers that close after 5 s and after 75 s, and the default limits, all in scaled time; the pauses are just below and
     * just above each limit. Whatever the pause, one write is one arrival.
     */
    @Test
    fun aWriteAfterAnyPauseArrivesOnceAndAReadSucceeds() = onIo {
        class Row(val server: Duration, val scale: Int, val pauses: List<Double>)
        val rows = listOf(Row(5.seconds, 2, listOf(3.5, 4.5, 5.5)), Row(75.seconds, 5, listOf(3.5, 4.5, 28.0, 32.0, 72.0, 78.0)))
        val policy = ConnectionPolicy()
        rows.flatMap { row -> row.pauses.flatMap { p -> listOf(read, write).map { Triple(row, p.seconds, it) } } }.map { (row, pause, operation) ->
            async {
                val case = "server ${row.server}, pause $pause, ${operation.method}"
                ClosingServer(3, CloseBy.Fin, idleMillis = (row.server / row.scale).inWholeMilliseconds.toInt()).use { server ->
                    Client(server, ConnectionPolicy(policy.keepIdle / row.scale, policy.keepIdleForWrites / row.scale)).use { client ->
                        warm(client, 3)
                        delay(pause / row.scale)
                        assertIs<StapelResult.Ok<*>>(client.api.execute(operation, OperationCall()), case)
                        assertEquals(1, server.reached.size, "$case: arrivals")
                        // The common limits start at 60 s: under them a read meets no closed connection either.
                        if (operation === write || row.server >= 60.seconds) assertEquals(1, client.sends.get(), "$case: attempts")
                    }
                }
            }
        }.awaitAll()
    }

    /** The limit of the pool alone would let these writes out on connections idle for too long. */
    @Test
    fun aWriteLeavesOldConnectionsAloneAndTakesARecentOne() = onIo {
        ClosingServer(3, CloseBy.Fin, idleMillis = 60_000).use { server ->
            Client(server, ConnectionPolicy(1.minutes, 500.milliseconds)).use { client ->
                warm(client, 3)
                delay(1_000)
                assertIs<StapelResult.Ok<*>>(client.api.execute(write, OperationCall()))
                assertEquals(4, server.connections.get(), "none of the three old ones")
                assertEquals(1, client.sends.get(), "a refused connection is not an attempt")
            }
            ClosingServer(1, CloseBy.Fin, idleMillis = 60_000).use { single ->
                Client(single, ConnectionPolicy(1.minutes, 30.seconds)).use { client ->
                    warm(client, 1)
                    repeat(3) { assertIs<StapelResult.Ok<*>>(client.api.execute(write, OperationCall())) }
                    assertEquals(1, single.connections.get(), "a recent one is used")
                }
            }
        }
    }

    @Test
    fun theDefaultsStayUnderTheServersLimits() {
        assertTrue(ConnectionPolicy().keepIdleForWrites < 5.seconds)
        assertTrue(ConnectionPolicy().keepIdle < 60.seconds)
    }

    @Test
    fun theRequestsOfOneScreenShareAConnection() = onIo {
        ClosingServer(1, CloseBy.Fin, idleMillis = 60_000).use { server ->
            Client(server, ConnectionPolicy(), clock = Clock.System).use { client ->
                repeat(6) { assertIs<StapelResult.Ok<*>>(client.api.execute(if (it % 2 == 0) read else write, OperationCall())) }
                assertEquals(1, server.connections.get())
            }
        }
    }

    /** The pool's timer stands still while the device sleeps; the wall clock does not. */
    @Test
    fun aConnectionKeptBeforeASleepIsNotUsedAfterIt() = onIo {
        for (slept in listOf(10.minutes, -10.minutes)) ClosingServer(2, CloseBy.Fin, idleMillis = 60_000).use { server ->
            val clock = TestClock()
            Client(server, KEEP, clock = clock).use { client ->
                warm(client, 2)
                clock.set(clock.now() + slept)
                assertIs<StapelResult.Ok<*>>(client.api.execute(write, OperationCall()))
                assertEquals(3, server.connections.get(), "$slept")
            }
        }
    }

    /** The server resets the connection inside the TLS handshake: not one byte of the request existed. */
    @Test
    fun aRequestThatWasNeverWrittenIsReportedAsNotSent() = onIo {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                try {
                    while (true) server.accept().apply { getInputStream().read(); setSoLinger(true, 0); close() }
                } catch (_: IOException) {
                    // Closed by the test.
                }
            }
            okHttpTransport(CertificatePins.None).use { transport ->
                val outcome = transport.send(WireRequest("POST", "https://127.0.0.1:${server.localPort}/x", emptyList(), WireBody.Bytes("{}".encodeToByteArray(), "application/json")))
                assertFalse(assertIs<WireOutcome.Failure>(outcome).requestSent, outcome.toString())
                assertEquals(null, outcome.cause?.connectionReused, outcome.cause.toString())
            }
        }
    }

    @Test
    fun theLogNamesTheCauseAndNothingPrivate() = onIo {
        val lines = LinesOf(LogLevel.Info)
        ClosingServer(1, CloseBy.Fin).use { server ->
            Client(server, KEEP, logger = lines).use { client ->
                warm(client, 1)
                server.awaitIdleClose()
                client.api.execute(read, OperationCall(query = listOf("token" to "s3cret"), headers = listOf("X-Private" to "h1dden")))
            }
        }
        val line = lines.lines.single()
        assertTrue(line.startsWith("auth_me: attempt 1 failed"), line)
        assertTrue("Exception" in line && "(kept connection)" in line, line)
        for (private in listOf("s3cret", "h1dden", "/auth/api", "token")) assertFalse(private in line, line)
    }

    private companion object {
        /** Kept longer than the server does: what no limit can exclude, as when the close races the request. */
        val KEEP = ConnectionPolicy(1.minutes, 1.minutes)
    }
}
