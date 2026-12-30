@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import stapel.network.RefreshVerdict
import stapel.network.SessionMode
import stapel.runtime.DeviceOnlyStore
import stapel.testing.virtualTimeClock
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val WRONG_PASSWORD = "wrong password"

/** Rule 21, over a browser whose [Browser.jar] holds the cookies of one account, or of nobody. */
class SigningInTest {
    private class Browser(private val scope: TestScope, mode: SessionMode = SessionMode.HttpOnlyCookies, var jar: String? = null) {
        val clock = scope.virtualTimeClock()

        /** Refreshes sent, as "second account". */
        val sent = mutableListOf<String>()
        var revoked = 0
        var answers = true
        var asked = 0

        /** What the answer to a refresh waits for. */
        var wire: CompletableDeferred<Unit>? = null
        val ended = mutableListOf<SessionEnd>()

        val manager = SessionManager(
            SessionDependencies(RecordingVault(), scope.backgroundScope, clock, signOutMarks = marks()),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair) = refreshCookies()

                override suspend fun refreshCookies(): RefreshOutcome {
                    val account = jar
                    sent += "${scope.currentTime / 1000} $account"
                    wire?.await()
                    if (!answers) return RefreshOutcome.Transient("503")
                    jar = account
                    return account?.let { RefreshOutcome.Rotated(pair(it)) } ?: RefreshOutcome.Rejected(SessionEnd.Expired)
                }

                override suspend fun cookieStatus(): CookieStatus {
                    asked++
                    if (!answers) return CookieStatus.Unknown("503")
                    return jar?.let { CookieStatus.Live(it, SessionKind.Authenticated, accessValid = true, accessExpiresAt = clock.now() + 5.minutes) }
                        ?: CookieStatus.SignedOut
                }

                override suspend fun revoke(ended: TokenPair?, accountId: String?): RevokeOutcome {
                    revoked++
                    jar = null
                    return RevokeOutcome.Revoked
                }
            },
            SessionConfig(mode = mode, cookieProbe = CookieProbe.HintThenStatus),
        ).also { m -> m.registerLogoutHook { ended += it } }

        val account: String? get() = (manager.state.value as? SessionState.Authenticated)?.accountId

        fun pair(user: String): TokenPair {
            val now = clock.now()
            val claims = """{"user_id":"$user","iat":${now.epochSeconds},"exp":${(now + 15.minutes).epochSeconds}}"""
            return TokenPair("h.${Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(claims.encodeToByteArray())}.s", "refresh-$user")
        }

        /** The request and the [SessionManager.adopt] of its answer. */
        suspend fun signIn(user: String) {
            jar = user
            manager.adopt(pair(user), SessionKind.Authenticated)
        }

        suspend fun live(user: String) = apply {
            manager.restore()
            signIn(user)
        }

        private fun marks() = object : DeviceOnlyStore {
            private val kept = mutableMapOf<String, String>()

            override suspend fun read(key: String): String? = kept[key]

            override suspend fun write(key: String, value: String?) {
                if (value == null) kept -= key else kept[key] = value
            }
        }
    }

    /** Over a live session, and while whose the cookies are is not known yet. */
    @Test
    fun aSignInLeavesAfterTheRefreshOnTheWire() = runTest {
        for (known in listOf(true, false)) {
            val b = Browser(this, jar = "a")
            b.answers = known
            if (known) b.live("a") else b.manager.restore()
            val wire = CompletableDeferred<Unit>()
            b.wire = wire
            b.answers = true
            val old = launch { if (known) b.manager.refresh() else b.manager.recheck() }
            runCurrent()
            var left = false
            val signIn = launch {
                b.manager.signingIn {
                    left = true
                    b.signIn("b")
                }
            }
            advanceTimeBy(4.seconds)
            assertEquals(false, left, "known $known")
            b.wire = null
            wire.complete(Unit)
            old.join()
            signIn.join()
            assertEquals("b" to "b", b.jar to b.account, "known $known")
        }
    }

    /** The wait is over after 5 s; the answer that comes later still decides whose session it is. */
    @Test
    fun aRefreshThatTakesTooLongIsFollowedWhenItAnswers() = runTest {
        val b = Browser(this).live("a")
        val wire = CompletableDeferred<Unit>()
        b.wire = wire
        val old = launch { b.manager.refresh() }
        runCurrent()
        val signIn = launch { b.manager.signingIn { b.signIn("b") } }
        advanceTimeBy(4.seconds)
        assertEquals("a", b.account)
        advanceTimeBy(2.seconds)
        assertEquals("b", b.account)
        b.wire = null
        wire.complete(Unit)
        old.join()
        signIn.join()
        runCurrent()
        assertEquals("a", b.jar)
        assertEquals("a", b.account, "the app goes on under a's cookies")
    }

    /** Nothing holds back for an [SessionManager.adopt] alone: the refresh answered after it is followed too. */
    @Test
    fun aRefreshAnsweredAfterAnAdoptAloneIsFollowed() = runTest {
        val b = Browser(this).live("a")
        val wire = CompletableDeferred<Unit>()
        b.wire = wire
        val old = async { b.manager.refresh() }
        runCurrent()
        b.signIn("b")
        assertEquals("b", b.account)
        b.wire = null
        wire.complete(Unit)
        assertEquals<RefreshVerdict>(RefreshVerdict.SessionEnded, old.await())
        runCurrent()
        assertEquals("a" to "a", b.jar to b.account, "never b's screens under a's cookies")
    }

    /** However a sign-in fails, the session before it is what it was, and what waited for it refreshes once. */
    @Test
    fun aSignInThatFailsLetsOneRefreshGo() = runTest {
        for (failure in listOf("answered", "thrown", "cancelled")) {
            val b = Browser(this).live("a")
            val before = b.manager.state.value
            val refused = CompletableDeferred<Unit>()
            val signIn = launch {
                runCatching {
                    b.manager.signingIn {
                        refused.await()
                        if (failure == "thrown") error(WRONG_PASSWORD)
                    }
                }
            }
            runCurrent()
            val waiting: List<Deferred<RefreshVerdict>> = List(3) { async { b.manager.refresh() } }
            advanceTimeBy(2.seconds)
            assertEquals(emptyList(), b.sent, failure)
            if (failure == "cancelled") signIn.cancel() else refused.complete(Unit)
            runCurrent()
            assertEquals(1, b.sent.size, failure)
            waiting.forEach { assertIs<RefreshVerdict.Refreshed>(it.await(), failure) }
            assertEquals(before, b.manager.state.value, failure)
            assertEquals(emptyList(), b.ended, failure)
        }
    }

    /** Whoever asked for the refresh, or waited for it inside the sign-in, may go away: it is made for the others, once, and the next one too. */
    @Test
    fun aRefreshOutlivesWhoeverAskedForIt() = runTest {
        for (signInEnds in listOf("cancelled", "answered")) {
            val b = Browser(this).live("a")
            val wire = CompletableDeferred<Unit>()
            val done = CompletableDeferred<Unit>()
            val signIn = launch {
                b.manager.signingIn {
                    done.await()
                    // Lets the refresh go for itself, and gives up on it: from then on refreshes are held back again.
                    withTimeoutOrNull(1.seconds) { b.manager.refresh() }
                    awaitCancellation()
                }
            }
            runCurrent()
            val first = launch { b.manager.refresh() }
            runCurrent()
            val other = async { b.manager.refresh() }
            runCurrent()
            first.cancel()
            runCurrent()
            assertEquals(emptyList(), b.sent, signInEnds)
            if (signInEnds == "answered") {
                b.wire = wire
                done.complete(Unit)
                advanceTimeBy(2.seconds)
                assertEquals(1, b.sent.size)
                b.wire = null
                wire.complete(Unit)
                assertIs<RefreshVerdict.Refreshed>(other.await())
                val next = async { b.manager.refresh() }
                advanceTimeBy(2.seconds)
                assertEquals(1, b.sent.size, "beside the sign-in")
                signIn.cancel()
                assertIs<RefreshVerdict.Refreshed>(next.await())
                assertEquals(2, b.sent.size)
            } else {
                signIn.cancel()
                assertIs<RefreshVerdict.Refreshed>(other.await())
                assertEquals(1, b.sent.size)
                assertIs<RefreshVerdict.Refreshed>(b.manager.refresh())
            }
        }
    }

    /** A refresh without an answer is asked once more, after the sign-in that waited for it, and only when it still makes sense. */
    @Test
    fun aRepeatedRefreshWaitsForTheSignInToo() = runTest {
        for ((case, seconds) in listOf("b signs in" to 2, "refused in time" to 2, "refused too late" to 9)) {
            val b = Browser(this).live("a")
            val wire = CompletableDeferred<Unit>()
            b.wire = wire
            b.answers = false
            val old = async { b.manager.refresh() }
            runCurrent()
            val signIn = launch {
                b.manager.signingIn {
                    delay(seconds.seconds)
                    if (case == "b signs in") b.signIn("b")
                }
            }
            runCurrent()
            wire.complete(Unit)
            advanceTimeBy(1.seconds)
            assertEquals(1, b.sent.size, "$case: beside the sign-in")
            b.answers = true
            signIn.join()
            val verdict = old.await()
            assertEquals(if (case == "refused in time") 2 else 1, b.sent.size, case)
            assertEquals(case == "refused in time", verdict is RefreshVerdict.Refreshed, case)
            val next = if (case == "b signs in") "b" else "a"
            assertEquals(next to next, b.jar to b.account, case)
        }
    }

    /** Its request was answered, and set b's cookies, but nobody was left to take the answer: the page does not go on as a. */
    @Test
    fun aSignInCancelledAfterItsAnswerIsFoundInTheCookies() = runTest {
        for (before in listOf("a", null)) {
            val b = Browser(this)
            if (before != null) b.live(before) else b.manager.restore()
            val signIn = launch {
                b.manager.signingIn {
                    b.jar = "b"
                    awaitCancellation()
                }
            }
            runCurrent()
            assertEquals(before, b.account)
            signIn.cancel()
            runCurrent()
            assertEquals("b" to "b", b.jar to b.account, "before: $before")
        }
        // Cancelled while it still waited: nothing was sent, nothing is asked.
        val b = Browser(this).live("a")
        b.wire = CompletableDeferred()
        backgroundScope.launch { b.manager.refresh() }
        runCurrent()
        val waiting = launch { b.manager.signingIn { error("not reached") } }
        runCurrent()
        val asked = b.asked
        waiting.cancel()
        runCurrent()
        assertEquals(asked, b.asked)
    }

    /** Offline signed out, loaded again, and a sign-in that takes longer than a call is held back: the old sign-out is not made then. */
    @Test
    fun aHeldSignOutIsNotMadeUnderASlowSignIn() = runTest {
        val b = Browser(this).live("a")
        b.manager.logout(assertIs<SessionState.Authenticated>(b.manager.state.value).generation, revokeLater = true)
        val answered = CompletableDeferred<Unit>()
        val signIn = launch {
            b.manager.signingIn {
                b.jar = "a"
                answered.await()
                b.signIn("a")
            }
        }
        runCurrent()
        launch { b.manager.recheck() }
        advanceTimeBy(40.seconds)
        assertEquals(0, b.revoked)
        answered.complete(Unit)
        signIn.join()
        advanceTimeBy(1.minutes)
        assertEquals(0, b.revoked)
        assertEquals("a" to "a", b.jar to b.account)
    }

    /** Nor by the sign-in itself: a host that looks between the answer and [SessionManager.adopt] keeps its new session. */
    @Test
    fun anOwedSignOutIsNotMadeByALookInsideASignIn() = runTest {
        for (fails in listOf(false, true)) {
            val b = Browser(this).live("a")
            b.manager.logout(assertIs<SessionState.Authenticated>(b.manager.state.value).generation, revokeLater = true)
            b.manager.signingIn {
                b.jar = "a"
                b.manager.recheck()
                assertEquals(0, b.revoked)
                if (!fails) b.signIn("a")
            }
            runCurrent()
            // Nobody signed in after all: now it is made.
            assertEquals(if (fails) 1 else 0, b.revoked, "fails=$fails")
            assertEquals("a".takeUnless { fails }, b.account)
        }
    }

    /** What the sign-in itself waits for opens the way for a refresh, not for a sign-out: that one is given up at once. */
    @Test
    fun aHeldSignOutIsNotLetGoByWhatTheSignInNeeds() = runTest {
        for (late in listOf(true, false)) {
            val gate = SignInGate()
            gate.signIn {
                val held = async { gate.pass(late = late) { "made" } }
                runCurrent()
                assertEquals(false, held.isCompleted)
                assertEquals("made".takeIf { late }, gate.needing { held.await() })
            }
        }
        assertEquals(0L, currentTime)
    }

    @Test
    fun anErrorOfTheSignInIsItsCallersAndLetsTheRefreshesGo() = runTest {
        val b = Browser(this).live("a")
        val error = runCatching { b.manager.signingIn { error(WRONG_PASSWORD) } }.exceptionOrNull()
        assertEquals(WRONG_PASSWORD, error?.message)
        val at = currentTime
        assertIs<RefreshVerdict.Refreshed>(b.manager.refresh())
        assertEquals(at, currentTime)
    }

    /** Something slow in the block holds a refresh back for 10 s, not for as long as it takes. */
    @Test
    fun aRefreshIsNotHeldBackForLongerThanItsBound() = runTest {
        val b = Browser(this).live("a")
        val signIn = launch { b.manager.signingIn { awaitCancellation() } }
        runCurrent()
        val held = async { b.manager.refresh() }
        advanceTimeBy(9.seconds)
        assertEquals(emptyList(), b.sent)
        advanceTimeBy(2.seconds)
        assertEquals(listOf("10 a"), b.sent)
        assertIs<RefreshVerdict.Refreshed>(held.await())
        signIn.cancel()
    }

    /** Nested sign-ins, a refresh the sign-in needs itself, a look at the cookies, and a sign-out inside: nothing waits for itself. */
    @Test
    fun whatASignInNeedsItselfDoesNotWaitForIt() = runTest {
        val b = Browser(this).live("a")
        val session = assertIs<SessionState.Authenticated>(b.manager.state.value).generation
        b.manager.signingIn {
            // Held back already, by a caller outside.
            val outside = launch { b.manager.refresh() }
            runCurrent()
            assertEquals(emptyList(), b.sent)
            b.manager.signingIn { assertIs<RefreshVerdict.Refreshed>(b.manager.refresh()) }
            outside.join()
            b.manager.recheck()
            b.manager.signingOut(session) { b.manager.refresh() }
            b.signIn("b")
        }
        assertEquals("b", b.account)
        assertEquals(0L, currentTime)
    }

    /** A sign-out beside a sign-in: both end, whichever began first, and the refresh of the one is held back within its bound. */
    @Test
    fun aSignOutBesideASignInDoesNotLockUp() = runTest {
        for (outFirst in listOf(true, false)) {
            val b = Browser(this).live("a")
            val start = currentTime
            val session = assertIs<SessionState.Authenticated>(b.manager.state.value).generation
            val out = suspend { b.manager.signingOut(session) { delay(1.seconds); b.manager.refresh(); b.manager.logout(session) } }
            val into = suspend { b.manager.signingIn { delay(3.seconds); b.signIn("b") } }
            val both = if (outFirst) listOf(launch { out() }, launch { into() }) else listOf(launch { into() }, launch { out() })
            both.forEach { it.join() }
            assertTrue(currentTime - start <= 11_000, "${currentTime - start}")
            assertEquals("b", b.account, "outFirst $outFirst")
        }
    }

    /** A sign-out finished late clears the cookies: held back for a sign-in, it is not sent under the new account's. */
    @Test
    fun aLateSignOutIsNotSentUnderTheNewAccountsCookies() = runTest {
        val b = Browser(this).live("a")
        b.manager.logout(assertIs<SessionState.Authenticated>(b.manager.state.value).generation, revokeLater = true)
        assertEquals(0, b.revoked)
        val signIn = launch { b.manager.signingIn { delay(3.seconds); b.signIn("b") } }
        runCurrent()
        launch { b.manager.recheck() }
        signIn.join()
        advanceTimeBy(1.minutes)
        assertEquals(0, b.revoked)
        assertEquals("b" to "b", b.jar to b.account)
    }

    /** A bearer pair is nobody's but its session's: the block runs at once and holds nothing back. */
    @Test
    fun withBearerTokensNothingWaits() = runTest {
        val b = Browser(this, SessionMode.BearerTokens).live("a")
        val wire = CompletableDeferred<Unit>()
        b.wire = wire
        launch { b.manager.refresh() }
        runCurrent()
        b.manager.signingIn {
            assertEquals(0L, currentTime)
            wire.complete(Unit)
            runCurrent()
            assertIs<RefreshVerdict.Refreshed>(b.manager.refresh())
        }
        assertEquals(0L, currentTime)
    }
}
