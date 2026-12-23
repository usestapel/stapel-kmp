package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.network.RefreshVerdict
import stapel.network.SessionCredential
import stapel.network.SessionMode
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Rule 10: [SessionMode.HttpOnlyCookies]. The refresher stands in for the browser's cookie jar and the backend. */
@OptIn(ExperimentalCoroutinesApi::class)
class CookieSessionTest {
    private fun token(user: String, iat: Instant, exp: Instant, anonymous: Boolean = false): String {
        val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(
            "{\"user_id\":\"$user\",\"is_anonymous\":$anonymous,\"iat\":${iat.epochSeconds},\"exp\":${exp.epochSeconds}}".encodeToByteArray(),
        )
        return "eyJhbGciOiJIUzI1NiJ9.$payload.sig"
    }

    private inner class Harness(
        scope: TestScope,
        hinted: Boolean = false,
        probe: CookieProbe = CookieProbe.WhenHinted,
        var answer: suspend () -> RefreshOutcome = { RefreshOutcome.Transient("unset") },
    ) {
        val clock = FakeClock()
        val vault = RecordingVault()
        var cookieRefreshes = 0
        var gate: CompletableDeferred<Unit>? = null
        val refresher = object : TokenRefresher {
            override suspend fun refresh(current: TokenPair): RefreshOutcome = error("a cookie session never refreshes a pair")

            override suspend fun refreshCookies(): RefreshOutcome {
                cookieRefreshes++
                gate?.await()
                return answer()
            }
        }
        val manager = SessionManager(
            SessionDependencies(vault, scope.backgroundScope, clock, hint = SessionHint { hinted }),
            refresher,
            SessionConfig(mode = SessionMode.HttpOnlyCookies, cookieProbe = probe),
        )

        fun rotated(user: String = "u1", anonymous: Boolean = false, life: kotlin.time.Duration = 15.minutes) =
            RefreshOutcome.Rotated(TokenPair(token(user, clock.now(), clock.now() + life, anonymous), "refresh-ignored"))
    }

    @Test
    fun aSignInKeepsNoTokenAndTheCredentialIsTheCookieRotation() = runTest {
        val h = Harness(this)
        h.manager.restore()
        assertEquals(SessionState.Unauthenticated(null), h.manager.state.value, "no hint, no probe, no request")
        assertEquals(0, h.cookieRefreshes)
        h.manager.adopt(TokenPair(token("u1", h.clock.now(), h.clock.now() + 15.minutes), "r"), SessionKind.Authenticated)
        assertEquals(SessionState.Authenticated(1, "u1"), h.manager.state.value)
        assertNull(h.manager.accessToken(), "no bearer in cookie mode")
        assertNull(h.manager.currentTokens(), "no token is kept")
        assertTrue(h.vault.log.isEmpty(), "the vault is never touched: ${h.vault.log}")
        val credential = assertIs<SessionCredential.Cookies>(h.manager.authenticator.credential())
        assertEquals(1L, credential.rotation)
    }

    @Test
    fun aHintedStartProbesAndSettlesWithTheKindAndAccountOfTheAnswer() = runTest {
        val h = Harness(this, hinted = true)
        h.answer = { h.rotated("guest-7", anonymous = true) }
        h.manager.restore()
        assertEquals(1, h.cookieRefreshes)
        assertEquals(SessionState.Anonymous(1, "guest-7"), h.manager.state.value)
        assertNull(h.manager.currentTokens())
    }

    @Test
    fun aProbeThatFindsNothingSettlesQuietly() = runTest {
        for ((outcome, settled) in listOf(
            RefreshOutcome.Rejected(SessionEnd.Expired) to SessionState.Unauthenticated(null),
            RefreshOutcome.Transient("down") to SessionState.Undetermined,
        )) {
            val h = Harness(this, probe = CookieProbe.Always) { outcome }
            val events = mutableListOf<SessionEvent>()
            val collector = launch { h.manager.events.collect { events += it } }
            runCurrent()
            h.manager.restore()
            runCurrent()
            assertEquals(settled, h.manager.state.value, "$outcome")
            assertTrue(events.none { it is SessionEvent.Ended }, "a search that found nothing is no loss: $events")
            collector.cancel()
        }
        val never = Harness(this, hinted = true, probe = CookieProbe.Never)
        never.manager.restore()
        assertEquals(0, never.cookieRefreshes)
    }

    @Test
    fun concurrent401sShareOneCookieRefreshAndALate401IsAnsweredWithoutAnother() = runTest {
        val h = Harness(this)
        h.manager.restore()
        h.manager.adopt(TokenPair(token("u1", h.clock.now(), h.clock.now() + 15.minutes), "r"), SessionKind.Authenticated)
        val stale = h.manager.authenticator.credential()!!.stamp
        h.answer = { h.rotated() }
        h.gate = CompletableDeferred()
        val waiters = List(5) { async { h.manager.refresh(stale) } }
        runCurrent()
        h.gate!!.complete(Unit)
        val verdicts = waiters.awaitAll()
        assertEquals(1, h.cookieRefreshes, "single flight")
        val fresh = SessionCredential.Cookies(2).stamp
        verdicts.forEach { assertEquals(RefreshVerdict.Refreshed(fresh), it) }
        assertEquals(RefreshVerdict.Refreshed(fresh), h.manager.refresh(stale), "rule 3: the old rotation is answered at once")
        assertEquals(1, h.cookieRefreshes)
    }

    @Test
    fun theThreeOutcomesHoldInCookieMode() = runTest {
        val h = Harness(this)
        h.manager.restore()
        h.manager.adopt(TokenPair(token("u1", h.clock.now(), h.clock.now() + 15.minutes), "r"), SessionKind.Authenticated)
        h.answer = { RefreshOutcome.Transient("502") }
        assertEquals(RefreshVerdict.Unavailable, h.manager.refresh(null))
        assertIs<SessionState.Authenticated>(h.manager.state.value, "no verdict never signs out")
        h.answer = { RefreshOutcome.Rejected(SessionEnd.Revoked) }
        assertEquals(RefreshVerdict.SessionEnded, h.manager.refresh(null))
        assertEquals(SessionState.Unauthenticated(SessionEnd.Revoked), h.manager.state.value)
        assertNull(h.manager.authenticator.credential())
    }

    @Test
    fun anAccessCookieAboutToExpireIsRefreshedBeforeTheRequestLeaves() = runTest {
        val h = Harness(this)
        h.manager.restore()
        h.manager.adopt(TokenPair(token("u1", h.clock.now(), h.clock.now() + 15.minutes), "r"), SessionKind.Authenticated)
        h.clock.advance(14.minutes + 45.seconds)
        h.answer = { h.rotated() }
        val credential = assertIs<SessionCredential.Cookies>(h.manager.authenticator.credential())
        assertEquals(1, h.cookieRefreshes, "the expiry read from the sign-in answer's claims drives the proactive refresh")
        assertEquals(2L, credential.rotation)
    }
}
