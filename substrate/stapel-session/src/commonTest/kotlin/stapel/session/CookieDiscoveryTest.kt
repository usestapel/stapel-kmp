package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import stapel.network.RefreshVerdict
import stapel.network.SessionMode
import stapel.runtime.AppPhase
import stapel.runtime.NetworkStatus
import stapel.session.vault.StoredSession
import stapel.testing.RecordingLogger
import stapel.testing.FakeAppLifecycle
import stapel.testing.FakeConnectivity
import stapel.testing.virtualTimeClock
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Rules 11 to 14: what a cookie session does when its cookies, not the app, know the answer. */
@OptIn(ExperimentalCoroutinesApi::class)
class CookieDiscoveryTest {
    private inner class Harness(
        private val scope: TestScope,
        hinted: Boolean = false,
        config: SessionConfig = SessionConfig(mode = SessionMode.HttpOnlyCookies),
        legacy: RecordingVault? = null,
    ) {
        val clock = scope.virtualTimeClock()
        val connectivity = FakeConnectivity()
        val lifecycle = FakeAppLifecycle()
        val logger = RecordingLogger()

        /** Every call in order, with the virtual second it was made at. */
        val calls = mutableListOf<String>()
        val times = mutableListOf<Long>()
        var refresh: suspend () -> RefreshOutcome = { RefreshOutcome.Rejected(SessionEnd.Expired) }
        var legacyRefresh: suspend () -> RefreshOutcome = { error("not scripted") }
        var status: suspend () -> CookieStatus? = { CookieStatus.SignedOut }
        val events = mutableListOf<SessionEvent>()
        val ended = mutableListOf<SessionEnd>()

        val manager = SessionManager(
            SessionDependencies(
                RecordingVault(), scope.backgroundScope, clock, connectivity,
                hint = SessionHint { hinted }, lifecycle = lifecycle, legacyVault = legacy, logger = logger,
            ),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair): RefreshOutcome {
                    note("legacy:${current.refreshToken}")
                    return legacyRefresh()
                }

                override suspend fun refreshCookies(): RefreshOutcome {
                    note("refresh")
                    return refresh()
                }

                override suspend fun cookieStatus(): CookieStatus? {
                    note("status")
                    return status()
                }
            },
            config,
        )

        init {
            manager.registerLogoutHook { ended += it }
            scope.backgroundScope.launch { manager.events.toList(events) }
            scope.runCurrent()
        }

        private fun note(call: String) {
            calls += call
            times += scope.testScheduler.currentTime / 1000
        }

        fun rotated(user: String, life: Duration = 15.minutes) = RefreshOutcome.Rotated(pair(user, life))

        fun pair(user: String, life: Duration = 15.minutes): TokenPair {
            val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(
                "{\"user_id\":\"$user\",\"iat\":${clock.now().epochSeconds},\"exp\":${(clock.now() + life).epochSeconds}}".encodeToByteArray(),
            )
            return TokenPair("h.$payload.s", "refresh-$user")
        }

        fun live(user: String, access: Duration?) = CookieStatus.Live(
            user, SessionKind.Authenticated, accessValid = access != null, accessExpiresAt = access?.let { clock.now() + it },
        )

        suspend fun signedIn(user: String, life: Duration = 15.minutes): Harness = apply {
            manager.restore()
            manager.adopt(pair(user, life), SessionKind.Authenticated)
            calls.clear()
            times.clear()
        }
    }

    // --- rule 11 -------------------------------------------------------------------------------

    /** A refresher with a time limit of its own: its end is no answer, and ends neither the start nor whoever waits. */
    @Test
    fun aRefresherThatTimesOutByItselfIsNoAnswer() = runTest {
        for (hinted in listOf(true, false)) {
            val h = Harness(this, hinted = hinted)
            h.refresh = { withTimeout(1.seconds) { awaitCancellation() } }
            h.status = { withTimeout(1.seconds) { awaitCancellation() } }
            h.manager.restore()
            assertEquals<SessionState>(SessionState.Undetermined, h.manager.state.value, "hinted=$hinted")
            h.refresh = { h.rotated("a") }
            h.status = { h.live("a", access = 5.minutes) }
            advanceTimeBy(1.minutes)
            assertIs<SessionState.Authenticated>(h.manager.state.value, "hinted=$hinted")
            h.refresh = { withTimeout(1.seconds) { awaitCancellation() } }
            val waiting = List(2) { async { h.manager.refresh() } }
            waiting.forEach { assertEquals<RefreshVerdict>(RefreshVerdict.Unavailable, it.await(), "hinted=$hinted") }
            h.refresh = { h.rotated("a") }
            assertIs<RefreshVerdict.Refreshed>(h.manager.refresh(), "hinted=$hinted")
        }
    }

    @Test
    fun aProbeWithoutAVerdictIsUndeterminedAndIsRetriedWithBackoff() = runTest {
        val h = Harness(this, hinted = true)
        h.refresh = { RefreshOutcome.Transient("503") }
        h.manager.restore()
        assertEquals<SessionState>(SessionState.Undetermined, h.manager.state.value)
        assertNull(h.manager.authenticator.credential(), "a request does not wait for the verdict")
        advanceTimeBy(173.seconds)
        assertEquals(listOf(0L, 2, 7, 22, 52, 112, 172), h.times)
        assertEquals<SessionState>(SessionState.Undetermined, h.manager.state.value)
        h.refresh = { h.rotated("u1") }
        advanceTimeBy(60.seconds)
        assertEquals<SessionState>(SessionState.Authenticated(1, "u1"), h.manager.state.value)
        assertEquals(listOf<SessionEvent>(SessionEvent.Discovered("u1")), h.events)
        val asked = h.calls.size
        advanceTimeBy(5.minutes)
        assertEquals(asked, h.calls.size, "no question after the verdict")
    }

    /** An answer that asking again cannot change is asked for five times, by whatever call it came; the person asks from then on. */
    @Test
    fun aStartThatIsRefusedForGoodStopsAskingAndEndsNobody() = runTest {
        for (byStatus in listOf(false, true)) {
            val h = Harness(this, hinted = !byStatus)
            h.refresh = { RefreshOutcome.Transient("error.404.not_found", repeatable = false) }
            h.status = { CookieStatus.Unknown("error.404.not_found", repeatable = false) }
            h.manager.restore()
            advanceTimeBy(120.minutes)
            assertEquals(listOf(0L, 2, 7, 22, 52), h.times.map { it - h.times.first() }, "status=$byStatus")
            assertEquals<SessionState>(SessionState.Undetermined, h.manager.state.value)
            assertEquals(emptyList(), h.ended)
            assertEquals(emptyList(), h.events)

            // "Try again": one question; the retries are back as soon as asking again may help.
            assertEquals<SessionState>(SessionState.Undetermined, h.manager.recheck())
            advanceTimeBy(60.minutes)
            assertEquals(6, h.calls.size)
            // The person comes back: one more, each time.
            repeat(2) {
                h.lifecycle.set(AppPhase.Background)
                h.lifecycle.set(AppPhase.Foreground)
                advanceTimeBy(60.minutes)
                assertEquals(7 + it, h.calls.size)
            }
            h.refresh = { RefreshOutcome.Transient("503") }
            h.status = { CookieStatus.Unknown("503") }
            h.manager.recheck()
            h.refresh = { h.rotated("u1") }
            h.status = { h.live("u1", access = 5.minutes) }
            advanceTimeBy(3.seconds)
            assertEquals<SessionState>(SessionState.Authenticated(1, "u1"), h.manager.state.value)
        }
    }

    /** Only answers in a row count: a server that is down in between is not a refusal. */
    @Test
    fun aRefusalAmongFailuresDoesNotStopTheQuestions() = runTest {
        val h = Harness(this, hinted = true)
        h.refresh = { RefreshOutcome.Transient("x", repeatable = h.calls.size % 4 == 0) }
        h.manager.restore()
        advanceTimeBy(30.minutes)
        assertTrue(h.calls.size > 25, "${h.calls.size}")
    }

    /** A deploy answered 404 for a minute: the person who comes back is signed in. */
    @Test
    fun aServerThatIsBackIsFoundWhenThePersonOrTheNetworkIs() = runTest {
        for (byNetwork in listOf(false, true)) {
            val h = Harness(this, hinted = true)
            h.refresh = { RefreshOutcome.Transient("error.404.not_found", repeatable = false) }
            h.manager.restore()
            advanceTimeBy(10.minutes)
            h.refresh = { h.rotated("u1") }
            advanceTimeBy(10.minutes)
            assertEquals<SessionState>(SessionState.Undetermined, h.manager.state.value)
            if (byNetwork) {
                h.connectivity.set(NetworkStatus.Offline)
                runCurrent()
                h.connectivity.set(NetworkStatus.Online(metered = false))
            } else {
                h.lifecycle.set(AppPhase.Background)
                h.lifecycle.set(AppPhase.Foreground)
            }
            runCurrent()
            assertEquals<SessionState>(SessionState.Authenticated(1, "u1"), h.manager.state.value, "network $byNetwork")
        }
    }

    /** A sign-in overtakes a's refresh, a's cookies come last, and the server cannot say so at once: it is asked again. */
    @Test
    fun whoseTheCookiesAreIsAskedUntilTheServerSays() = runTest {
        for (answersAgain in listOf(true, false)) {
            val h = Harness(this, hinted = true)
            var jar = "a"
            h.refresh = { RefreshOutcome.Transient("503") }
            h.manager.restore()
            val wire = CompletableDeferred<Unit>()
            h.refresh = { wire.await().let { jar = "a" }.let { h.rotated("a") } }
            advanceTimeBy(3.seconds)
            jar = "b"
            h.manager.adopt(h.pair("b"), SessionKind.Authenticated)
            h.status = { CookieStatus.Unknown("503", repeatable = answersAgain) }
            wire.complete(Unit)
            advanceTimeBy(10.minutes)
            assertEquals("b", (h.manager.state.value as SessionState.Authenticated).accountId)
            val asked = h.calls.count { it == "status" }
            // Five answers that asking again cannot change are enough.
            if (!answersAgain) assertEquals(5, asked)
            h.refresh = { h.rotated(jar) }
            h.status = { h.live(jar, access = 5.minutes) }
            advanceTimeBy(61.seconds)
            assertEquals(if (answersAgain) "a" else "b", (h.manager.state.value as SessionState.Authenticated).accountId)
        }
    }

    /** The question belongs to the session it was asked for: a sign-out ends it. */
    @Test
    fun whoseTheCookiesAreIsNotAskedForASessionThatIsOver() = runTest {
        val h = Harness(this, hinted = true)
        h.refresh = { RefreshOutcome.Transient("503") }
        h.manager.restore()
        val wire = CompletableDeferred<Unit>()
        h.refresh = { wire.await().let { h.rotated("a") } }
        advanceTimeBy(3.seconds)
        h.manager.adopt(h.pair("b"), SessionKind.Authenticated)
        h.status = { CookieStatus.Unknown("503") }
        wire.complete(Unit)
        advanceTimeBy(3.seconds)
        h.manager.logout()
        val asked = h.calls.size
        advanceTimeBy(10.minutes)
        assertEquals(asked, h.calls.size)
        assertIs<SessionState.Unauthenticated>(h.manager.state.value)
    }

    /**
     * a is unknown and its refresh is on the wire when b signs in: the answer sets the browser's cookies all the same. The
     * app never goes on as anybody else than the cookies are of.
     */
    @Test
    fun aRefreshAnsweredAfterASignInNeverLeavesTheAppUnderOtherCookies() = runTest {
        for (lastWord in listOf("a", "b")) {
            val h = Harness(this, hinted = true)
            var jar = "a"
            h.refresh = { RefreshOutcome.Transient("503") }
            h.status = { h.live(jar, access = 5.minutes) }
            h.manager.restore()
            val wire = CompletableDeferred<Unit>()
            h.refresh = {
                val sent = jar
                wire.await()
                if (sent == lastWord) jar = sent
                h.rotated(sent)
            }
            advanceTimeBy(3.seconds)
            assertEquals("refresh", h.calls.last())
            jar = "b"
            h.manager.adopt(h.pair("b"), SessionKind.Authenticated)
            assertEquals("b", (h.manager.state.value as SessionState.Authenticated).accountId)
            wire.complete(Unit)
            runCurrent()
            assertEquals(lastWord, jar)
            assertEquals(jar, (h.manager.state.value as SessionState.Authenticated).accountId)
            assertEquals(if (jar == "a") listOf(SessionEnd.AccountChanged) else emptyList(), h.ended)
        }
    }

    /** The page may never renew: the start says so once, whatever the hint says, and asks nothing more. */
    @Test
    fun aStartThePageMayNotRenewSaysWhyAndKeepsWhatWasNotSent() = runTest {
        for ((hinted, probe) in listOf(true to CookieProbe.HintThenStatus, false to CookieProbe.Always)) {
            val h = Harness(this, hinted = hinted, config = SessionConfig(mode = SessionMode.HttpOnlyCookies, cookieProbe = probe))
            h.refresh = { RefreshOutcome.Rejected(SessionEnd.Expired, "origin", unasked = true) }
            h.manager.restore()
            advanceTimeBy(60.minutes)
            assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Expired), h.manager.state.value)
            assertTrue(h.manager.keepsUnsent(SessionEnd.Expired))
            assertEquals(listOf("refresh", "status"), h.calls)
        }
    }

    // --- rule 4a beside rules 11 to 13 -----------------------------------------------------------

    private val lost = RefreshOutcome.Transient("connection closed")

    /** Five tries of two questions each, whatever they are; none of them is repeated at once. */
    @Test
    fun theWorstStartSendsTenRequestsAndThenWaitsForThePerson() = runTest {
        val h = Harness(this, hinted = true)
        h.refresh = { RefreshOutcome.Rejected(SessionEnd.Expired) }
        h.status = { CookieStatus.Unknown("error.404.not_found", repeatable = false) }
        h.manager.restore()
        advanceTimeBy(120.minutes)
        assertEquals(List(5) { listOf("refresh", "status") }.flatten(), h.calls)
    }

    @Test
    fun aStartWhoseRefreshIsLostAsksOncePerTry() = runTest {
        val h = Harness(this, hinted = true)
        h.refresh = { lost }
        h.manager.restore()
        assertEquals(1, h.calls.size)
        advanceTimeBy(3.seconds)
        assertEquals(2, h.calls.size)
    }

    @Test
    fun onlyALostRefreshOfAKnownSessionIsRepeatedNeverAnAnsweredOne() = runTest {
        val refused = RefreshOutcome.Rejected(SessionEnd.Expired, "error.403.refresh_origin_unproven", unasked = true)
        val unreadable = RefreshOutcome.Transient("unreadable 200", repeatable = false)
        for ((answers, sent) in listOf(listOf(lost, lost) to 2, listOf(unreadable) to 1, listOf(refused) to 1, listOf(lost, refused) to 2)) {
            val h = Harness(this).signedIn("u1", life = 1.minutes)
            val left = ArrayDeque<RefreshOutcome>(answers)
            h.refresh = { left.removeFirst() }
            h.manager.refresh()
            assertEquals(sent, h.calls.count { it == "refresh" }, "$answers")
            val ends = refused in answers
            assertEquals(if (ends) listOf(SessionEnd.Expired) else emptyList(), h.ended, "$answers")
            if (ends) assertTrue(h.manager.keepsUnsent(SessionEnd.Expired))
        }
    }

    @Test
    fun aLostRefreshIsNotRepeatedForSomebodyWhoIsGone() = runTest {
        for (signOut in listOf(true, false)) {
            val h = Harness(this).signedIn("u1")
            val wire = CompletableDeferred<Unit>()
            h.refresh = { wire.await(); lost }
            h.status = { h.live("u2", access = 5.minutes) }
            val verdict = async { h.manager.refresh() }
            runCurrent()
            if (signOut) h.manager.logout() else h.manager.adopt(h.pair("u2"), SessionKind.Authenticated)
            val settled = h.manager.state.value
            wire.complete(Unit)
            advanceTimeBy(10.seconds)
            assertFalse(verdict.await() is RefreshVerdict.Refreshed)
            assertEquals(1, h.calls.count { it == "refresh" }, "signOut=$signOut")
            assertEquals(settled, h.manager.state.value)
        }
    }

    /** The start's own refresh is answered after b signed in: b's cookies are asked about, and b's lost refresh goes twice, no more. */
    @Test
    fun theQuestionAfterALateAnswerRepeatsALostRefreshOnce() = runTest {
        val h = Harness(this, hinted = true)
        h.refresh = { RefreshOutcome.Transient("503") }
        h.manager.restore()
        val wire = CompletableDeferred<Unit>()
        h.refresh = { wire.await(); h.rotated("a") }
        advanceTimeBy(3.seconds)
        h.manager.adopt(h.pair("b"), SessionKind.Authenticated)
        h.calls.clear()
        h.refresh = { lost }
        h.status = { CookieStatus.SignedOut }
        wire.complete(Unit)
        advanceTimeBy(5.minutes)
        assertEquals(listOf("status", "refresh", "refresh"), h.calls)
        assertEquals("b", (h.manager.state.value as SessionState.Authenticated).accountId)
    }

    /** The log names the code and the page, and nothing of the credential. */
    @Test
    fun aRefusalIsLoggedWithItsCodeAndThePage() = runTest {
        val h = Harness(this).signedIn("u1", life = 1.minutes)
        h.refresh = { RefreshOutcome.Rejected(SessionEnd.Expired, "error.403.some_code", unasked = true) }
        h.manager.refresh()
        val line = h.logger.records.single { "error.403.some_code" in it.message }.message
        assertTrue((pageOrigin()?.let { "page $it" } ?: "no page") in line, line)
        assertFalse(h.logger.contains("refresh-u1") || h.logger.contains("h."), "${h.logger.records}")
    }

    @Test
    fun theNetworkOrTheForegroundCutsTheBackoffShort() = runTest {
        val h = Harness(this)
        h.status = { CookieStatus.Unknown("offline") }
        h.manager.restore()
        advanceTimeBy(23.seconds)
        assertEquals(listOf(0L, 2, 7, 22), h.times)
        h.connectivity.set(NetworkStatus.Offline)
        h.connectivity.set(NetworkStatus.Online(metered = true))
        runCurrent()
        assertEquals(5, h.calls.size, "the network returned")
        h.lifecycle.set(AppPhase.Background)
        runCurrent()
        assertEquals(5, h.calls.size)
        h.status = { CookieStatus.SignedOut }
        h.lifecycle.set(AppPhase.Foreground)
        runCurrent()
        assertEquals(6, h.calls.size, "the app came to the front")
        assertEquals<SessionState>(SessionState.Unauthenticated(null), h.manager.state.value)
    }

    @Test
    fun aSignInOrASignOutEndsTheUndeterminedStateAndALateAnswerChangesNothing() = runTest {
        for (signOut in listOf(true, false)) {
            val h = Harness(this)
            h.status = { CookieStatus.Unknown() }
            h.manager.restore()
            val late = CompletableDeferred<CookieStatus?>()
            h.status = { late.await() }
            h.refresh = { h.rotated("late") }
            advanceTimeBy(3.seconds)
            if (signOut) h.manager.logout() else h.manager.adopt(h.pair("u2"), SessionKind.Authenticated)
            h.status = { h.live("u2", access = 5.minutes) }
            val settled = h.manager.state.value
            assertEquals(if (signOut) SessionState.Unauthenticated(SessionEnd.Logout) else SessionState.Authenticated(1, "u2"), settled)
            late.complete(h.live("late", 5.minutes))
            advanceTimeBy(2.minutes)
            assertEquals(settled, h.manager.state.value)
        }
    }

    // --- the default probe ---------------------------------------------------------------------

    @Test
    fun withoutAReadableHintOneStatusCallFindsTheSession() = runTest {
        val h = Harness(this)
        h.status = { h.live("u1", access = null) }
        h.refresh = { h.rotated("u1") }
        h.manager.restore()
        assertEquals(listOf("status", "refresh"), h.calls)
        assertEquals<SessionState>(SessionState.Authenticated(1, "u1"), h.manager.state.value)
    }

    @Test
    fun aVisitorWhoNeverSignedInCostsOneStatusCall() = runTest {
        val h = Harness(this)
        h.manager.restore()
        advanceTimeBy(10.minutes)
        assertEquals(listOf("status"), h.calls)
        assertEquals<SessionState>(SessionState.Unauthenticated(null), h.manager.state.value)
        assertTrue(h.events.isEmpty())
    }

    @Test
    fun whenHintedStillAsksNothingWithoutTheHint() = runTest {
        val h = Harness(this, config = SessionConfig(mode = SessionMode.HttpOnlyCookies, cookieProbe = CookieProbe.WhenHinted))
        h.manager.restore()
        assertTrue(h.calls.isEmpty())
        assertEquals<SessionState>(SessionState.Unauthenticated(null), h.manager.state.value)
    }

    // --- rule 12 -------------------------------------------------------------------------------

    @Test
    fun aDeadRefreshWithALiveAccessCookieIsSignedInUntilThatExpires() = runTest {
        val h = Harness(this, hinted = true)
        h.status = { h.live("u1", access = 10.minutes) }
        h.manager.restore()
        assertEquals(listOf("refresh", "status"), h.calls)
        assertEquals<SessionState>(SessionState.Authenticated(1, "u1"), h.manager.state.value)
        advanceTimeBy(9.minutes + 50.seconds)
        assertNotNull(h.manager.authenticator.credential())
        assertEquals(2, h.calls.size, "a refresh known to be dead is not tried before requests")
        h.status = { CookieStatus.SignedOut }
        advanceTimeBy(12.seconds)
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Expired), h.manager.state.value)
    }

    @Test
    fun theExpiryCheckWithoutAVerdictKeepsTheSessionAndAsksAgain() = runTest {
        val h = Harness(this, hinted = true)
        h.status = { h.live("u1", access = 1.minutes) }
        h.manager.restore()
        h.refresh = { RefreshOutcome.Transient("down") }
        advanceTimeBy(62.seconds)
        assertIs<SessionState.Authenticated>(h.manager.state.value)
        // The other front end renewed the cookies meanwhile.
        h.refresh = { h.rotated("u1") }
        advanceTimeBy(3.seconds)
        assertEquals<SessionState>(SessionState.Authenticated(1, "u1"), h.manager.state.value)
        assertTrue(h.ended.isEmpty())
    }

    @Test
    fun aRunningSessionSurvivesARefusedRefreshWhileItsAccessCookieLives() = runTest {
        val h = Harness(this).signedIn("u1")
        h.status = { h.live("u1", access = 20.seconds) }
        advanceTimeBy(14.minutes + 40.seconds)
        assertNotNull(h.manager.authenticator.credential(), "the request goes out on the access cookie")
        assertEquals(listOf("refresh", "status"), h.calls)
        assertIs<SessionState.Authenticated>(h.manager.state.value)
        h.status = { CookieStatus.SignedOut }
        advanceTimeBy(22.seconds)
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Expired), h.manager.state.value)
    }

    @Test
    fun aRefusedAccessAndARefusedRefreshEndTheSessionEvenWithoutAStatus() = runTest {
        val h = Harness(this).signedIn("u1")
        h.status = { CookieStatus.Unknown("503") }
        assertEquals(RefreshVerdict.Unavailable, h.manager.refresh(null), "the access cookie may still be good")
        val stamp = h.manager.authenticator.credential()!!.stamp
        assertEquals(RefreshVerdict.SessionEnded, h.manager.refresh(stamp))
    }

    // --- rule 13 -------------------------------------------------------------------------------

    @Test
    fun aRefreshThatAnswersAnotherAccountSwitchesTheSession() = runTest {
        val h = Harness(this).signedIn("old")
        val states = mutableListOf<SessionState>()
        backgroundScope.launch { h.manager.state.toList(states) }
        val old = h.manager.authenticator.credential()!!
        h.refresh = { h.rotated("new") }
        val verdict = async { h.manager.authenticator.refresh(old) }
        runCurrent()
        assertEquals(RefreshVerdict.SessionEnded, verdict.await(), "the old account's request is not re-sent as the new one")
        assertEquals<SessionState>(SessionState.Authenticated(2, "new"), h.manager.state.value)
        assertEquals(listOf(SessionEnd.AccountChanged), h.ended, "the path of a sign-out: every logout hook ran")
        assertEquals(
            listOf(SessionEvent.Ended(SessionEnd.AccountChanged), SessionEvent.AccountSwitched("old", "new")),
            h.events,
        )
        assertEquals(RefreshVerdict.SessionEnded, h.manager.authenticator.refresh(old))
    }

    @Test
    fun recheckFindsTheOtherAccountAndLeavesTheSameOneAlone() = runTest {
        val h = Harness(this).signedIn("u1")
        h.status = { h.live("u1", access = 5.minutes) }
        assertEquals<SessionState>(SessionState.Authenticated(1, "u1"), h.manager.recheck())
        assertEquals(listOf("status"), h.calls)
        h.status = { h.live("u2", access = 5.minutes) }
        h.refresh = { h.rotated("u2") }
        assertEquals<SessionState>(SessionState.Authenticated(2, "u2"), h.manager.recheck())
        h.status = { CookieStatus.Unknown() }
        assertEquals<SessionState>(SessionState.Authenticated(2, "u2"), h.manager.recheck(), "no verdict changes nothing")
    }

    @Test
    fun recheckAdoptsASessionTheAppDidNotKnow() = runTest {
        val h = Harness(this)
        h.manager.restore()
        assertEquals<SessionState>(SessionState.Unauthenticated(null), h.manager.state.value)
        h.status = { h.live("u1", access = 5.minutes) }
        assertEquals<SessionState>(SessionState.Authenticated(1, "u1"), h.manager.recheck())
        runCurrent()
        assertEquals(listOf<SessionEvent>(SessionEvent.Discovered("u1")), h.events)
    }

    // --- rule 14 -------------------------------------------------------------------------------

    private fun legacy() = RecordingVault(StoredSession(TokenPair("legacy-access", "legacy-refresh"), SessionKind.Authenticated))

    @Test
    fun aLegacyPairIsDeletedUnsentWhenACookieSessionExists() = runTest {
        val vault = legacy()
        val h = Harness(this, legacy = vault)
        h.status = { h.live("cookie", access = 5.minutes) }
        h.refresh = { h.rotated("cookie") }
        h.manager.restore()
        assertEquals(listOf("status", "refresh"), h.calls)
        assertNull(vault.record)
        assertEquals<SessionState>(SessionState.Authenticated(1, "cookie"), h.manager.state.value)
    }

    @Test
    fun aLegacyPairIsSentOnceWhenThereIsNoCookieSessionAndThenDeleted() = runTest {
        for (accepted in listOf(true, false)) {
            val vault = legacy()
            val h = Harness(this, legacy = vault)
            h.legacyRefresh = { if (accepted) h.rotated("u1") else RefreshOutcome.Rejected(SessionEnd.Expired) }
            h.manager.restore()
            advanceTimeBy(5.minutes)
            assertEquals(listOf("status", "legacy:legacy-refresh"), h.calls)
            assertNull(vault.record)
            assertNull(h.manager.currentTokens())
            assertEquals(if (accepted) SessionState.Authenticated(1, "u1") else SessionState.Unauthenticated(null), h.manager.state.value)
        }
    }

    /** The server refuses the cookies of this page, not a pair in the body of a request: that may still open the session. */
    @Test
    fun aLegacyPairIsSentAlsoWhenThePageMayNotRenew() = runTest {
        for (accepted in listOf(true, false)) {
            val vault = legacy()
            val h = Harness(this, hinted = true, legacy = vault)
            h.refresh = { RefreshOutcome.Rejected(SessionEnd.Expired, "origin", unasked = true) }
            h.legacyRefresh = { if (accepted) h.rotated("u1") else RefreshOutcome.Rejected(SessionEnd.Expired) }
            h.manager.restore()
            advanceTimeBy(5.minutes)
            assertEquals(1, h.calls.count { it.startsWith("legacy") })
            assertNull(vault.record)
            assertEquals(if (accepted) SessionState.Authenticated(1, "u1") else SessionState.Unauthenticated(SessionEnd.Expired), h.manager.state.value)
        }
    }

    @Test
    fun aLegacyPairWaitsForAVerdictOnTheCookiesAndIsNeverSentTwice() = runTest {
        val vault = legacy()
        val h = Harness(this, legacy = vault)
        h.status = { CookieStatus.Unknown() }
        h.legacyRefresh = { RefreshOutcome.Transient("cut off") }
        h.manager.restore()
        assertNotNull(vault.record, "a cookie session may exist: neither sent nor deleted")
        h.status = { CookieStatus.SignedOut }
        advanceTimeBy(3.seconds)
        assertNull(vault.record)
        assertEquals<SessionState>(SessionState.Undetermined, h.manager.state.value, "the lost answer may have set the cookies")
        advanceTimeBy(5.minutes)
        assertEquals(1, h.calls.count { it.startsWith("legacy") })
        assertEquals<SessionState>(SessionState.Unauthenticated(null), h.manager.state.value)
    }

    @Test
    fun aBearerSessionAsksNothing() = runTest {
        val h = Harness(this, hinted = true, config = Bearer, legacy = legacy())
        h.manager.restore()
        assertEquals<SessionState>(SessionState.Unauthenticated(null), h.manager.recheck())
        assertTrue(h.calls.isEmpty())
    }
}
