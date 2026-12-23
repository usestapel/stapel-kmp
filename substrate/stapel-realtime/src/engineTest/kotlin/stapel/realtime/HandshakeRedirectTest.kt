package stapel.realtime

import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import stapel.network.CredentialOrigins
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** What this target's socket does with a redirected handshake, against a real loopback server. */
class HandshakeRedirectTest {
    @Test
    fun aRedirectedHandshakeIsRefusedAndTheBearerGoesNoFurther() = runTest(timeout = 60.seconds) {
        val seen = MutableStateFlow(emptyList<Pair<String, String?>>())
        val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            routing {
                get("/{path}") {
                    seen.update { it + (call.request.uri to call.request.headers["Authorization"]) }
                    if (call.request.uri == "/same" || call.request.uri == "/other") {
                        // `127.0.0.1` is another origin than the `localhost` the socket was opened at.
                        val host = if (call.request.uri == "/same") "localhost" else "127.0.0.1"
                        call.response.header("Location", "http://$host:${call.request.local.localPort}/landing")
                        call.respondText("", status = HttpStatusCode.Found)
                    } else {
                        call.respondText("landed")
                    }
                }
            }
        }
        server.startSuspend(wait = false)
        try {
            val base = "localhost:${server.engine.resolvedConnectors().first().port}"
            val origins = CredentialOrigins(setOf("http://$base"), allowCleartext = true)
            withContext(Dispatchers.Default) {
                for (path in listOf("/same", "/other")) {
                    val open = platformRealtimeTransport().open(SocketRequest(origins.target("ws://$base$path")!!, "t1"))
                    assertEquals<SocketOpen>(SocketOpen.Rejected(302), open)
                }
            }
            assertEquals(listOf("/same" to "Bearer t1", "/other" to "Bearer t1"), seen.value, "a redirect was followed")
        } finally {
            server.stopSuspend(gracePeriodMillis = 0, timeoutMillis = 500)
        }
    }
}
