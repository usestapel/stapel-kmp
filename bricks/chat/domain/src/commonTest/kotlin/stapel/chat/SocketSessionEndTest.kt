package stapel.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.network.CredentialOrigins
import stapel.network.SessionMode
import stapel.realtime.RealtimeClient
import stapel.realtime.RealtimeDependencies
import stapel.realtime.RealtimeRefusal
import stapel.realtime.testing.FakeRealtimeServer
import stapel.session.CookieStatus
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.virtualTimeClock
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes

/** The socket's close and the session's end, with the real session manager between them. */
@OptIn(ExperimentalCoroutinesApi::class)
class SocketSessionEndTest {
    private fun token(user: String): String =
        "h." + Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"user_id":"$user","exp":4000000000}""".encodeToByteArray()) + ".s"

    /** 4401 for a session the server has ended: one refresh, refused; the session is over and nothing asks again. */
    @Test
    fun aSocketClosedForAnEndedSessionEndsItAfterOneRefresh() = runTest {
        for (mode in listOf(SessionMode.BearerTokens, SessionMode.HttpOnlyCookies)) {
            var refreshes = 0
            val clock = virtualTimeClock()
            val sessions = SessionManager(
                SessionDependencies(InMemoryTokenVault(), backgroundScope, clock),
                object : TokenRefresher {
                    override suspend fun refresh(current: TokenPair) = refused()

                    override suspend fun refreshCookies() = refused()

                    override suspend fun cookieStatus() = CookieStatus.SignedOut

                    private fun refused(): RefreshOutcome {
                        refreshes++
                        return RefreshOutcome.Rejected(SessionEnd.Revoked, "error.401.refresh_revoked")
                    }
                },
                SessionConfig(mode = mode),
            )
            sessions.restore()
            sessions.adopt(TokenPair(token("u1"), "r1"), SessionKind.Authenticated)
            val server = FakeRealtimeServer()
            val client = RealtimeClient(
                RealtimeDependencies(server, sessions.authenticator, CredentialOrigins(setOf("https://host.test")), backgroundScope, clock, Random(1)),
            )
            val sub = client.subscribe("chat:conv:7", "wss://host.test/ws/chat/7", lastSeq = { 0 }) {}
            val before = refreshes
            server.nextConnection().accept().also { it.awaitHello() }.close(4401)
            runCurrent()
            assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Revoked), sessions.state.value, "$mode")
            assertEquals(RealtimeRefusal.Session, sub.status.value.refusal, "$mode")
            advanceTimeBy(60.minutes)
            assertEquals(1, refreshes - before, "$mode")
            assertEquals(1, server.connections.size, "$mode")
        }
    }
}
