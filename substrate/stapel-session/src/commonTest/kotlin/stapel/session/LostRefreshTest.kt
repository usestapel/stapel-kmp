package stapel.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.network.RefreshVerdict
import stapel.session.vault.StoredSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A refresh the server carried out and whose answer never came. */
@OptIn(ExperimentalCoroutinesApi::class)
class LostRefreshTest {
    private val clock = FakeClock()
    private val start = clock.now()

    /** The backend's rule: the token rotated last is answered with the same new pair for 10 s, and afterwards ends the session. */
    private inner class Server {
        private var current = "refresh-A"
        private var previous: String? = null
        private var issued = pair("A", start + 20.seconds)
        private var rotatedAt = Instant.DISTANT_PAST
        private var revoked = false
        var rotations = 0
        val presented = mutableListOf<String>()

        /** How many of the next answers are lost, and how long the client takes to notice each. */
        var losses = 0
        var noticedAfter = Duration.ZERO

        /** How long each next answer takes. */
        val delays = ArrayDeque<Duration>()

        suspend fun refresh(token: String): RefreshOutcome {
            presented += token
            val answer = when {
                revoked -> RefreshOutcome.Rejected(SessionEnd.Revoked)
                token == current -> {
                    rotations++
                    previous = current
                    current = "refresh-R$rotations"
                    rotatedAt = clock.now()
                    issued = TokenPair(jwt("R$rotations", clock.now() + 15.minutes), current)
                    RefreshOutcome.Rotated(issued)
                }
                token == previous && clock.now() - rotatedAt <= 10.seconds -> RefreshOutcome.Rotated(issued)
                else -> RefreshOutcome.Rejected(SessionEnd.Revoked).also { revoked = true }
            }
            delays.removeFirstOrNull()?.let { pass(it) }
            if (losses == 0) return answer
            losses--
            clock.advance(noticedAfter)
            return RefreshOutcome.Transient("connection closed")
        }

        /** The clock goes with the waiting. */
        private suspend fun pass(time: Duration) {
            var left = time
            while (left > Duration.ZERO) {
                delay(1.seconds)
                clock.advance(1.seconds)
                left -= 1.seconds
            }
        }
    }

    private suspend fun TestScope.session(
        server: Server,
        vault: RecordingVault = RecordingVault(StoredSession(pair("A", start + 20.seconds), SessionKind.Authenticated)),
    ) = SessionManager(
        SessionDependencies(vault, backgroundScope, clock),
        TokenRefresher { server.refresh(it.refreshToken) },
        Bearer,
    ).also { it.restore() }

    @Test
    fun anAnswerLostIsAskedForAgainWhileTheServerStillGivesIt() = runTest {
        val server = Server().apply { losses = 1 }
        val session = session(server)
        assertEquals(jwt("R1", start + 15.minutes), session.accessToken())
        assertEquals(listOf("refresh-A", "refresh-A"), server.presented)
        assertEquals(1, server.rotations)
        clock.advance(5.minutes)
        assertEquals(jwt("R1", start + 15.minutes), session.accessToken())
        assertEquals(SessionState.Authenticated(1), session.state.value, "signed out for a lost answer")
    }

    @Test
    fun allWaitersShareTheRepetition() = runTest {
        val server = Server().apply { losses = 1 }
        val session = session(server)
        val tokens = List(10) { async { session.accessToken() } }.awaitAll()
        assertEquals(setOf<String?>(jwt("R1", start + 15.minutes)), tokens.toSet())
        assertEquals(2, server.presented.size)
    }

    @Test
    fun aSecondLossWaitsForTheNextCall() = runTest {
        val server = Server().apply { losses = 2 }
        val session = session(server)
        assertEquals(RefreshVerdict.Unavailable, session.refresh(null))
        assertEquals(2, server.presented.size)
        assertEquals(SessionState.Authenticated(1), session.state.value)
    }

    /** Slow is not lost: the answer is waited for, and nothing is sent twice. */
    @Test
    fun aSlowAnswerIsWaitedFor() = runTest {
        for (time in listOf(3.seconds, 6.seconds, 12.seconds)) {
            val server = Server().apply { delays += time }
            val session = session(server)
            assertIs<RefreshVerdict.Refreshed>(session.refresh(null), "$time")
            assertEquals(1 to 1, server.rotations to server.presented.size, "$time")
            assertEquals(SessionState.Authenticated(1), session.state.value, "$time")
        }
    }

    /** Noticed too late, the repetition would itself be the replay that ends the session. */
    @Test
    fun aLossNoticedAfterTheGracePeriodIsNotRepeated() = runTest {
        val server = Server().apply { losses = 1; noticedAfter = 30.seconds }
        val session = session(server)
        assertEquals(RefreshVerdict.Unavailable, session.refresh(null))
        assertEquals(1, server.presented.size)
        assertEquals(SessionState.Authenticated(1), session.state.value)
    }
}
