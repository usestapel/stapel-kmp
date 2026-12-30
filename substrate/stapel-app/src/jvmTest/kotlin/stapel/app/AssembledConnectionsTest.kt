package stapel.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.koin.dsl.module
import stapel.app.di.StapelApp
import stapel.app.di.stapelApp
import stapel.auth.ui.di.AuthBrick
import stapel.config.Posture
import stapel.network.ConnectionPolicy
import stapel.network.NetworkConfig
import stapel.profiles.api.ProfilesApi
import stapel.profiles.ui.di.ProfilesBrick
import stapel.result.StapelResult
import stapel.runtime.Connectivity
import stapel.runtime.NetworkStatus
import stapel.runtime.PlatformContext
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.testEnvironment
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/**
 * The assembled desktop app with nothing between it and a server that closes idle connections: its own transport,
 * its own [Connectivity] and session. Only the vault is a fake.
 */
class AssembledConnectionsTest {
    /** Rotates the pair on the refresh endpoint and answers an empty list to the current access token. */
    private class Server : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val open = ConcurrentHashMap.newKeySet<Socket>()
        private val lock = Any()
        private var generation = 1
        private var accepted = "access-1"

        /** Requests read whole: the path, and the body of a refresh. */
        val arrived = CopyOnWriteArrayList<String>()

        /** Holds the answers for [READ] until that many of them wait, so that each has a connection of its own. */
        @Volatile var together: CountDownLatch? = null

        /** The refresh is read, carried out, and its answer never sent. */
        @Volatile var refreshAnswerLost = false

        /** How long after the refresh its connection breaks. */
        @Volatile var lossAfterMillis = 0L
        val base = "http://127.0.0.1:${socket.localPort}/"

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = try { socket.accept() } catch (_: IOException) { break }
                    open += client
                    thread(isDaemon = true) {
                        try { client.use(::serve) } catch (_: IOException) { /* Closed by either side. */ } finally { open -= client }
                    }
                }
            }
        }

        fun arrivals(part: String) = arrived.count { part in it }

        /** The reads of the test and the refreshes, in order. */
        fun sessionTraffic() = arrived.filter { READ in it || REFRESH in it }

        /** The access token in use is refused from now on. */
        fun accessExpires() = synchronized(lock) { accepted = "none" }

        /** What an idle limit does to every connection. */
        suspend fun closeIdle() {
            open.forEach { it.close() }
            delay(200.milliseconds)
        }

        private fun serve(client: Socket) {
            val input = BufferedInputStream(client.getInputStream())
            while (true) {
                val lines = generateSequence { line(input) }.takeWhile { it.isNotEmpty() }.toList()
                if (lines.isEmpty()) return
                fun header(name: String) = lines.firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim()
                val body = String(input.readNBytes(header("Content-Length")?.toInt() ?: 0))
                val path = lines[0].split(' ')[1]
                arrived += "$path $body"
                val answer = if (path == REFRESH) {
                    synchronized(lock) {
                        generation++
                        accepted = "access-$generation"
                        """{"access":"access-$generation","refresh":"refresh-$generation"}"""
                    }.takeUnless { refreshAnswerLost } ?: run {
                        refreshAnswerLost = false
                        Thread.sleep(lossAfterMillis)
                        return
                    }
                } else {
                    if (path == READ) together?.apply { countDown() }?.await(5, TimeUnit.SECONDS)
                    "[]".takeIf { path != READ || header("Authorization") == "Bearer ${synchronized(lock) { accepted }}" }
                }
                val text = answer ?: """{"localizable_error":"error.401.token_not_valid","error":"test"}"""
                val head = "HTTP/1.1 ${if (answer == null) "401 Unauthorized" else "200 OK"}\r\nContent-Type: application/json\r\nContent-Length: ${text.length}\r\n\r\n"
                client.getOutputStream().apply { write((head + text).toByteArray()); flush() }
            }
        }

        private fun line(input: BufferedInputStream): String? {
            val text = StringBuilder()
            while (true) {
                when (val c = input.read()) {
                    -1 -> return null
                    '\n'.code -> return text.toString().trimEnd('\r')
                    else -> text.append(c.toChar())
                }
            }
        }

        override fun close() {
            socket.close()
            open.forEach { it.close() }
        }
    }

    private fun app(server: Server, connections: ConnectionPolicy = ConnectionPolicy()): StapelApp = stapelApp(PlatformContext()) {
        environment(testEnvironment(server.base, Posture.Prototype))
        network(NetworkConfig(connections = connections))
        bricks(AuthBrick(), ProfilesBrick())
        overrides(module { single<TokenVault> { InMemoryTokenVault() } })
        global(false)
    }

    private fun test(connections: ConnectionPolicy = ConnectionPolicy(), block: suspend CoroutineScope.(Server, StapelApp) -> Unit) =
        runBlocking(Dispatchers.IO) {
            withTimeout(60.seconds) { Server().use { server -> app(server, connections).use { block(server, it) } } }
        }

    private suspend fun StapelApp.read() = koin.get<ProfilesApi>().getMyBlocked()

    private suspend fun CoroutineScope.signedInWith(kept: Int, server: Server, app: StapelApp) {
        val sessions = app.koin.get<SessionManager>()
        sessions.restore()
        sessions.adopt(TokenPair("access-1", "refresh-1"), SessionKind.Authenticated)
        server.together = CountDownLatch(kept)
        (1..kept).map { async { app.read() } }.awaitAll().forEach { assertIs<StapelResult.Ok<*>>(it) }
        server.together = null
    }

    /** The next protected call has to renew the pair before anything else. */
    private suspend fun StapelApp.accessIsOver() =
        koin.get<SessionManager>().adopt(TokenPair("access-1", "refresh-1", Clock.System.now() - 1.minutes), SessionKind.Authenticated)

    private fun signedIn(app: StapelApp) = assertIs<SessionState.Authenticated>(app.koin.get<SessionManager>().state.value)

    @Test
    fun aScreenOpensAfterTheServerClosedEveryKeptConnection() {
        for (kept in 1..4) test { server, app ->
            signedInWith(kept, server, app)
            val statuses = CopyOnWriteArrayList<NetworkStatus>()
            val watch = launch { app.koin.get<Connectivity>().status.collect { statuses += it } }
            server.closeIdle()
            val before = server.arrivals(READ)
            assertIs<StapelResult.Ok<*>>(app.read(), "$kept kept")
            assertEquals(1, server.arrivals(READ) - before, "$kept kept: arrivals")
            assertTrue(NetworkStatus.Offline !in statuses, "$kept kept: $statuses")
            watch.cancel()
        }
    }

    @Test
    fun aRefreshAfterAPauseTakesANewConnection() = test(ConnectionPolicy(1.minutes, 300.milliseconds)) { server, app ->
        signedInWith(2, server, app)
        server.closeIdle()
        delay(400.milliseconds)
        app.accessIsOver()
        assertIs<StapelResult.Ok<*>>(app.read())
        assertEquals(1, server.arrivals(REFRESH))
        signedIn(app)
    }

    /** The close beat the refresh: it never arrived, and goes again on a new connection. The person sees nothing. */
    @Test
    fun aRefreshLostOnAClosedConnectionIsNeitherASignOutNorASpentToken() = test(ConnectionPolicy(1.minutes, 1.minutes)) { server, app ->
        signedInWith(3, server, app)
        server.closeIdle()
        app.accessIsOver()
        server.accessExpires()
        server.arrived.clear()
        assertIs<StapelResult.Ok<*>>(app.read())
        assertEquals(listOf(FIRST_REFRESH, "$READ "), server.sessionTraffic(), "the refresh arrived once")
        signedIn(app)
    }

    /** Carried out, and the answer lost: asked for again at once, within the server's grace period, before anything else. */
    @Test
    fun aRefreshWhoseAnswerWasLostIsAskedForAgainAtOnce() = test { server, app ->
        signedInWith(1, server, app)
        server.refreshAnswerLost = true
        app.accessIsOver()
        server.arrived.clear()
        assertIs<StapelResult.Ok<*>>(app.read())
        assertEquals(listOf(FIRST_REFRESH, FIRST_REFRESH, "$READ "), server.sessionTraffic())
        signedIn(app)
    }

    /** On a new connection nothing excuses the loss: it must not be taken for "offline", which holds the repetition for 5 s. */
    @Test
    fun aRefreshLostOnANewConnectionIsAskedForAgainAtOnce() {
        for (noticed in listOf(1.seconds, 4.seconds)) test(ConnectionPolicy(1.minutes, 1.milliseconds)) { server, app ->
            signedInWith(1, server, app)
            server.refreshAnswerLost = true
            server.lossAfterMillis = noticed.inWholeMilliseconds
            app.accessIsOver()
            server.arrived.clear()
            delay(50.milliseconds)
            val statuses = CopyOnWriteArrayList<NetworkStatus>()
            val watch = launch { app.koin.get<Connectivity>().status.collect { statuses += it } }
            val (answer, took) = measureTimedValue { app.read() }
            watch.cancel()
            assertIs<StapelResult.Ok<*>>(answer, "noticed after $noticed")
            assertEquals(listOf(FIRST_REFRESH, FIRST_REFRESH, "$READ "), server.sessionTraffic())
            assertTrue(took < noticed + 2.seconds, "noticed after $noticed, answered after $took")
            assertTrue(NetworkStatus.Offline !in statuses, "$statuses")
            signedIn(app)
        }
    }

    private companion object {
        const val READ = "/profiles/api/v1/me/blocked"
        const val REFRESH = "/auth/api/v1/token/refresh/"
        const val FIRST_REFRESH = """$REFRESH {"refresh":"refresh-1"}"""
    }
}
