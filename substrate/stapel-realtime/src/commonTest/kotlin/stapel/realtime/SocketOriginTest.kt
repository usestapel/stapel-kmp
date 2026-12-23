package stapel.realtime

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.network.CredentialOrigins
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.realtime.testing.FakeRealtimeServer
import stapel.testing.virtualTimeClock
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** A socket is opened only at the app's own origin; anywhere else it is refused before a handshake. */
@OptIn(ExperimentalCoroutinesApi::class)
class SocketOriginTest {
    private object Session : RequestAuthenticator {
        override suspend fun accessToken(): String = "t1"

        override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.NoSession
    }

    private val server = FakeRealtimeServer()

    private fun TestScope.client() =
        RealtimeClient(RealtimeDependencies(server, Session, CredentialOrigins(setOf("https://host.test")), backgroundScope, virtualTimeClock(), Random(1)))

    @Test
    fun aSocketOutsideTheOriginIsRefusedAndNothingIsSent() = runTest {
        val foreign = listOf(
            "wss://evil.example/ws/chat/7",
            "ws://host.test/ws/chat/7",
            "wss://host.test:8443/ws/chat/7",
            "wss://host.test@evil.example/ws/chat/7",
            "wss://evil.example\\@host.test/ws/chat/7",
            "https://host.test/ws/chat/7",
            "/ws/chat/7",
            "",
        )
        val client = client()
        for (url in foreign) {
            val sub = client.subscribe("s:$url", url) {}
            runCurrent()
            assertEquals(StreamState.Refused to RealtimeRefusal.ForeignOrigin, sub.status.value.let { it.state to it.refusal }, url)
        }
        assertEquals(emptyList(), server.connections.map { it.request.url }, "no handshake leaves")
    }
}
