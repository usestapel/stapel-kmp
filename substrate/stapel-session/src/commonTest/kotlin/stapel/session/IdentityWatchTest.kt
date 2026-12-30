@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer
import stapel.network.ExpectedAccount
import stapel.network.IdentityVerdict
import stapel.network.NetworkConfig
import stapel.network.NetworkDependencies
import stapel.network.RefreshVerdict
import stapel.network.SessionMode
import stapel.network.StapelTransport
import stapel.network.deliver
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.runtime.AppPhase
import stapel.runtime.NetworkStatus
import stapel.testing.FakeAppLifecycle
import stapel.testing.FakeConnectivity
import stapel.testing.FakeTransport
import stapel.testing.SequentialIdGenerator
import stapel.testing.testEnvironment
import stapel.testing.virtualTimeClock
import stapel.wire.AuthRequirement
import stapel.wire.BodyEncoding
import stapel.wire.CallAccount
import stapel.wire.DeferredWrite
import stapel.wire.ErrorDecoder
import stapel.wire.OperationCall
import stapel.wire.OperationKind
import stapel.wire.OperationSpec
import stapel.wire.ResponseKind
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Rules 13 and 15: every observation of whose the cookies are is compared with whose the session is. */
class IdentityWatchTest {
    private class Harness(private val scope: TestScope, mode: SessionMode = SessionMode.HttpOnlyCookies) {
        val clock = scope.virtualTimeClock()
        val lifecycle = FakeAppLifecycle()
        val connectivity = FakeConnectivity()
        val calls = mutableListOf<String>()
        val events = mutableListOf<SessionEvent>()

        /** What each question is answered with; the account the cookies are of now is [cookies]. */
        var cookies: String? = "a"
        var status: suspend () -> CookieStatus? = {
            cookies?.let { CookieStatus.Live(it, SessionKind.Authenticated, accessValid = true, accessExpiresAt = clock.now() + 5.minutes) } ?: CookieStatus.SignedOut
        }
        var refresh: suspend () -> RefreshOutcome = { cookies?.let { RefreshOutcome.Rotated(pair(it)) } ?: RefreshOutcome.Rejected(SessionEnd.Expired) }

        val manager = SessionManager(
            SessionDependencies(RecordingVault(), scope.backgroundScope, clock, lifecycle = lifecycle, connectivity = connectivity),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair): RefreshOutcome = refreshCookies()

                override suspend fun refreshCookies(): RefreshOutcome {
                    calls += "refresh"
                    return this@Harness.refresh()
                }

                override suspend fun cookieStatus(): CookieStatus? {
                    calls += "status"
                    return status()
                }
            },
            SessionConfig(mode = mode),
        )

        init {
            scope.backgroundScope.launch { manager.events.toList(events) }
            scope.runCurrent()
        }

        fun pair(user: String?): TokenPair {
            val claims = "{${user?.let { "\"user_id\":\"$it\"," }.orEmpty()}\"iat\":${clock.now().epochSeconds},\"exp\":${(clock.now() + 15.minutes).epochSeconds}}"
            return TokenPair("h.${Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(claims.encodeToByteArray())}.s", "r-$user")
        }

        suspend fun signedIn(): Harness = apply {
            manager.restore()
            manager.adopt(pair("a"), SessionKind.Authenticated)
            scope.runCurrent()
            calls.clear()
            events.clear()
        }

        fun comeBack() {
            lifecycle.set(AppPhase.Background)
            scope.runCurrent()
            lifecycle.set(AppPhase.Foreground)
            scope.runCurrent()
        }

        val account: String? get() = (manager.state.value as? SessionState.Authenticated)?.accountId
    }

    private val switched = listOf(SessionEvent.Ended(SessionEnd.AccountChanged), SessionEvent.AccountSwitched("a", "b"))

    @Test
    fun comingBackToTheAppFindsAnotherAccountsCookies() = runTest {
        val h = Harness(this).signedIn()
        h.cookies = "b"
        assertEquals("a", h.account, "nothing was observed yet")
        h.comeBack()
        assertEquals("b", h.account)
        assertEquals<List<SessionEvent>>(switched, h.events)
    }

    @Test
    fun aReturnIsHeardWhenTheSignInCameBeforeTheStart() = runTest {
        val h = Harness(this)
        h.manager.adopt(h.pair("a"), SessionKind.Authenticated)
        h.manager.restore()
        runCurrent()
        h.calls.clear()
        h.events.clear()
        h.cookies = "b"
        h.comeBack()
        assertEquals("b", h.account)
        assertEquals<List<SessionEvent>>(switched, h.events)
    }

    @Test
    fun aReturnIsHeardAfterASignInWithoutAStart() = runTest {
        val h = Harness(this)
        h.manager.adopt(h.pair("a"), SessionKind.Authenticated)
        runCurrent()
        h.calls.clear()
        h.events.clear()
        h.cookies = "b"
        h.comeBack()
        assertEquals("b", h.account)
        assertEquals<List<SessionEvent>>(switched, h.events)
    }

    /** The start has asked as a, b signs in in another tab, and the person is back before the dispatcher's next turn. */
    @Test
    fun aReturnWhileTheStartIsStillAskingIsLookedAtAfterIt() = runTest {
        val h = Harness(this)
        val plain = h.refresh
        h.refresh = {
            plain().also {
                h.refresh = plain
                h.cookies = "b"
                h.lifecycle.set(AppPhase.Background)
                h.lifecycle.set(AppPhase.Foreground)
            }
        }
        h.manager.restore()
        assertEquals("a", h.account, "what the start had asked")
        runCurrent()
        assertEquals("b", h.account)
        assertEquals<List<SessionEvent>>(switched, h.events)
    }

    @Test
    fun comingBackAsTheSameAccountCostsOneStatusCall() = runTest {
        val h = Harness(this).signedIn()
        h.comeBack()
        assertEquals(listOf("status"), h.calls)
        assertEquals("a", h.account)
        assertTrue(h.events.isEmpty())
    }

    @Test
    fun manyReturnsAreAskedAboutOneAtATimeAndNotMoreOftenThanThePause() = runTest {
        val h = Harness(this).signedIn()
        val answer = CompletableDeferred<Unit>()
        val plain = h.status
        h.status = { answer.await(); plain() }
        h.comeBack()
        repeat(5) {
            advanceTimeBy(1.seconds)
            h.comeBack()
        }
        assertEquals(listOf("status"), h.calls, "one question in flight")
        answer.complete(Unit)
        runCurrent()
        assertEquals(1, h.calls.size, "the next one waits for the pause")
        advanceTimeBy(2001.milliseconds)
        assertEquals(2, h.calls.size, "the returns during the first question are one more question")
        advanceTimeBy(1.minutes)
        assertEquals(2, h.calls.size)
    }

    @Test
    fun aDeferredWriteWaitsForTheAnswerOfAReturn() = runTest {
        val h = Harness(this).signedIn()
        val answer = CompletableDeferred<Unit>()
        val plain = h.status
        h.status = { answer.await(); plain() }
        h.cookies = "b"
        h.comeBack()
        val settled = async { h.manager.authenticator.settleIdentity() }
        runCurrent()
        assertFalse(settled.isCompleted)
        answer.complete(Unit)
        runCurrent()
        assertTrue(settled.isCompleted)
        assertEquals("b", h.account, "the write finds the switch made")
    }

    /** The question is the session's own: asked as the account of the write it is made in, it would not be sent. */
    @Test
    fun aRecheckInsideADeferredWriteIsNotThatAccountsCall() = runTest {
        val h = Harness(this).signedIn()
        val askedAs = mutableListOf<String?>()
        val status = h.status
        val refresh = h.refresh
        h.status = { askedAs += currentCoroutineContext()[CallAccount]?.id; status() }
        h.refresh = { askedAs += currentCoroutineContext()[CallAccount]?.id; refresh() }
        h.cookies = "b"
        withContext(CallAccount("a")) { h.manager.recheck() }
        assertEquals("b", h.account)
        assertEquals(listOf<String?>(null, null), askedAs)
    }

    @Test
    fun aDeliveryCancelledDuringItsRecheckEndsAndTheQuestionIsStillAnswered() = runTest {
        val h = Harness(this).signedIn()
        val answer = CompletableDeferred<Unit>()
        val status = h.status
        h.status = { answer.await(); status() }
        h.cookies = "b"
        val kept = object : DeferredWrite {
            override val accountId = "a"
            override val workspaceId: String? = null
        }
        var ended: Throwable? = null
        var sent = false
        val delivery = launch {
            try {
                kept.deliver<Unit, TransportFailure> {
                    h.manager.recheck()
                    sent = true
                    StapelResult.Ok(Unit)
                }
            } catch (e: Throwable) {
                ended = e
                throw e
            }
        }
        runCurrent()
        delivery.cancel()
        runCurrent()
        assertTrue(delivery.isCompleted && delivery.isCancelled, "the caller does not wait for the answer")
        assertIs<CancellationException>(ended)
        assertFalse(sent)
        assertEquals("a", h.account)
        answer.complete(Unit)
        runCurrent()
        assertEquals("b", h.account)
        assertEquals<List<SessionEvent>>(switched, h.events, "one switch, not a half of one")
        h.cookies = "a"
        h.manager.recheck()
        assertEquals("a", h.account, "the next question is not blocked")
    }

    @Test
    fun aReturnWithoutAVerdictOrWithoutASessionChangesNothing() = runTest {
        val h = Harness(this).signedIn()
        h.status = { CookieStatus.Unknown("offline") }
        h.comeBack()
        assertEquals("a", h.account)
        h.manager.logout()
        h.calls.clear()
        advanceTimeBy(5.seconds)
        h.comeBack()
        assertTrue(h.calls.isEmpty(), "nobody is signed in: nothing to compare")
    }

    @Test
    fun aReturnMadeOfflineIsAskedAboutAgainWhenTheNetworkIsBack() = runTest {
        val h = Harness(this).signedIn()
        val plain = h.status
        h.connectivity.set(NetworkStatus.Offline)
        h.status = { CookieStatus.Unknown("offline") }
        h.cookies = "b"
        h.comeBack()
        assertEquals("a", h.account)
        advanceTimeBy(1.minutes)
        h.status = plain
        h.connectivity.set(NetworkStatus.Online(metered = false))
        runCurrent()
        assertEquals("b", h.account)
    }

    @Test
    fun aBearerSessionAsksNothing() = runTest {
        val h = Harness(this, SessionMode.BearerTokens).signedIn()
        h.cookies = "b"
        h.comeBack()
        assertEquals("a", h.account)
        assertTrue(h.calls.isEmpty())
        assertEquals(null, h.manager.authenticator.caller(), "a bearer call is bound to its first credential")
    }

    @Test
    fun cookiesOfAnotherAccountEndTheSessionWhateverTheRefreshSays() = runTest {
        val transient = Harness(this).signedIn()
        transient.cookies = "b"
        transient.refresh = { RefreshOutcome.Transient("503") }
        transient.status = { CookieStatus.Live("b", SessionKind.Authenticated, accessValid = false, accessExpiresAt = null) }
        transient.manager.recheck()
        assertEquals("b", transient.account, "a's session went on under b's cookies")

        val refused = Harness(this).signedIn()
        refused.refresh = { RefreshOutcome.Rejected(SessionEnd.Expired) }
        refused.status = { CookieStatus.Live("b", SessionKind.Authenticated, accessValid = false, accessExpiresAt = null) }
        refused.manager.recheck()
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.AccountChanged), refused.manager.state.value)

        val unnamed = Harness(this).signedIn()
        unnamed.cookies = "b"
        unnamed.refresh = { RefreshOutcome.Rotated(unnamed.pair(null)) }
        unnamed.manager.recheck()
        assertEquals("b", unnamed.account)
    }

    @Test
    fun aRefreshThatNamesNobodyIsCheckedWithTheStatusCall() = runTest {
        val h = Harness(this).signedIn()
        h.refresh = { RefreshOutcome.Rotated(h.pair(null)) }
        assertIs<RefreshVerdict.Refreshed>(h.manager.refresh())
        assertEquals("a", h.manager.authenticator.credential()?.accountId, "the account is not forgotten")
        h.cookies = "b"
        assertEquals<RefreshVerdict>(RefreshVerdict.SessionEnded, h.manager.refresh())
        assertEquals("b", h.account)
    }

    /**
     * The answer to this tab's sign-in as b comes after another tab signed in as c: whose the session is, the cookies say.
     * The person was away, so the tab knows that somebody may have.
     */
    @Test
    fun aSignInAnsweredAfterAnotherTabsIsTheAccountOfTheCookies() = runTest {
        for (signedOut in listOf(true, false)) for (last in listOf("c", "b")) {
            val h = Harness(this).signedIn()
            if (signedOut) {
                h.cookies = null
                h.manager.logout()
            }
            h.cookies = "c"
            h.comeBack()
            assertEquals(if (signedOut) null else "c", h.account)
            h.cookies = last
            h.manager.adopt(h.pair("b"), SessionKind.Authenticated)
            runCurrent()
            assertEquals(last, h.account, "signed out before: $signedOut")
            assertEquals(last, h.manager.authenticator.credential()?.accountId)
        }
    }

    @Test
    fun aSignInOnAPageNobodyLeftAsksNothing() = runTest {
        val h = Harness(this).signedIn()
        h.cookies = null
        h.manager.logout()
        h.calls.clear()
        h.manager.adopt(h.pair("b"), SessionKind.Authenticated)
        h.manager.adopt(h.pair("b"), SessionKind.Authenticated)
        assertEquals("b", h.account)
        assertTrue(h.calls.isEmpty(), "${h.calls}")
    }

    @Test
    fun aSignInGoesOnWhenNobodySaysWhoseTheCookiesAre() = runTest {
        val h = Harness(this).signedIn()
        h.status = { kotlinx.coroutines.awaitCancellation() }
        h.manager.adopt(h.pair("b"), SessionKind.Authenticated)
        assertEquals("b", h.account)
    }

    /** What the person sees on their return is asked for together with whose the cookies are: the answer to that comes first. */
    @Test
    fun aReadAnsweredWhileTheCookiesAreAskedAboutWaitsForTheVerdict() = runTest {
        for (answered in listOf(true, false)) {
            val h = Harness(this).signedIn()
            val answer = CompletableDeferred<Unit>()
            val plain = h.status
            h.status = { answer.await(); plain() }
            h.cookies = "b"
            h.comeBack()
            val wire = FakeTransport()
            wire.enqueueJson(200, "\"b's\"")
            val seenAs = async {
                transport(h, wire).execute(READ, OperationCall())
                h.account
            }
            runCurrent()
            assertEquals(1, wire.requests.size)
            assertFalse(seenAs.isCompleted, "b's data was handed over while the session is still a's")
            if (answered) {
                answer.complete(Unit)
                runCurrent()
                assertEquals("b", seenAs.await())
            } else {
                advanceTimeBy(1001.milliseconds)
                assertTrue(seenAs.isCompleted, "a question without an answer holds a read for ever")
            }
        }
    }

    @Test
    fun aCallMadeBeforeTheSwitchIsNotSentWhenTheSwitchLandsWhileItsCredentialIsRefreshed() = runTest {
        val h = Harness(this).signedIn()
        advanceTimeBy(15.minutes - 5.seconds)
        val answer = CompletableDeferred<Unit>()
        val plain = h.refresh
        h.refresh = { answer.await(); plain() }
        val wire = FakeTransport()
        val sending = async { transport(h, wire).execute(WRITE, OperationCall()) }
        runCurrent()
        h.cookies = "b"
        answer.complete(Unit)
        assertIs<StapelResult.Err<*>>(sending.await())
        assertEquals("b", h.account)
        assertTrue(wire.requests.isEmpty(), "a's write went out with b's cookies")
    }

    @Test
    fun aWriteTheServerRefusesAsAnotherAccountsEndsTheSession() = runTest {
        val h = Harness(this).signedIn()
        val wire = FakeTransport()
        wire.enqueueEnvelope(409, ExpectedAccount.DEFAULT_MISMATCH_CODE, error = "no", language = "en")
        h.cookies = "b"
        val result = transport(h, wire).execute(WRITE, OperationCall())
        assertIs<TransportFailure.Unauthenticated>((result as StapelResult.Err).error)
        assertEquals("b", h.account)
        assertEquals<List<SessionEvent>>(switched, h.events)
        assertEquals(listOf<String?>("a"), wire.requests.map { it.header(ExpectedAccount.DEFAULT_HEADER) }, "sent once, as a")
    }

    @Test
    fun aRefusedWriteGoesAgainOnlyWhenTheCookiesAreStillThisAccounts() = runTest {
        for ((status, sent, refreshes) in listOf<Triple<CookieStatus, Int, Int>>(
            Triple(CookieStatus.Live("A", SessionKind.Authenticated, accessValid = true, accessExpiresAt = null), 2, 0),
            // A service out of the refresh cookie's reach answers an expired access cookie with this 409.
            Triple(CookieStatus.Live("A", SessionKind.Authenticated, accessValid = false, accessExpiresAt = null), 2, 1),
            // The refresh cookie is out of the status call's reach: the refresh says who it is.
            Triple(CookieStatus.SignedOut, 2, 1),
            Triple(CookieStatus.Unknown("offline"), 1, 0),
        )) {
            val h = Harness(this).signedIn()
            h.status = { status }
            h.calls.clear()
            val wire = FakeTransport()
            wire.enqueueEnvelope(409, ExpectedAccount.DEFAULT_MISMATCH_CODE, error = "no", language = "en")
            wire.enqueue(200, "\"done\"")
            val result = transport(h, wire).execute(WRITE, OperationCall())
            assertEquals(sent, wire.requests.size, "$status")
            assertEquals(sent == 2, result is StapelResult.Ok, "$status")
            assertEquals(refreshes, h.calls.count { it == "refresh" }, "$status")
            assertEquals("a", h.account)
            assertTrue(h.events.none { it is SessionEvent.Ended || it is SessionEvent.AccountSwitched }, "${h.events}")
        }
    }

    /** A page that comes back as another account's: every write it had under way is refused at once. */
    @Test
    fun writesRefusedTogetherAskOnce() = runTest {
        for ((cookies, sent) in listOf("a" to 16, "b" to 8)) {
            val h = Harness(this).signedIn()
            val answer = CompletableDeferred<Unit>()
            val plain = h.status
            h.status = { answer.await(); plain() }
            h.cookies = cookies
            val wire = FakeTransport()
            repeat(8) { wire.enqueueEnvelope(409, ExpectedAccount.DEFAULT_MISMATCH_CODE, error = "no", language = "en") }
            wire.fallback = { stapel.network.WireOutcome.Response(200, emptyList(), "\"done\"".encodeToByteArray()) }
            val t = transport(h, wire)
            val writes = List(8) { async { t.execute(WRITE, OperationCall()) } }
            runCurrent()
            answer.complete(Unit)
            writes.forEach { assertEquals(cookies == "a", it.await() is StapelResult.Ok) }
            assertEquals(listOf("status"), h.calls.filter { it == "status" }, cookies)
            assertEquals(sent, wire.requests.size)
            assertEquals(cookies, h.account)
        }
    }

    /** The person tapped "sign out" on a's screen; b's session is not what they meant. */
    @Test
    fun aSignOutOfAFormerSessionLeavesTheCurrentOneAlone() = runTest {
        val h = Harness(this).signedIn()
        val former = (h.manager.state.value as SessionState.Authenticated).generation
        h.cookies = "b"
        h.manager.recheck()
        h.manager.logout(former)
        assertEquals("b", h.account)
        h.manager.logout((h.manager.state.value as SessionState.Authenticated).generation)
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout), h.manager.state.value)
    }

    @Test
    fun aSignInThatOvertakesTheFarewellIsNotSignedOut() = runTest {
        val h = Harness(this).signedIn()
        val farewell = CompletableDeferred<Unit>()
        h.manager.registerFarewellHook { farewell.await() }
        val out = async { h.manager.logout() }
        runCurrent()
        h.cookies = "b"
        h.manager.adopt(h.pair("b"), SessionKind.Authenticated)
        farewell.complete(Unit)
        out.await()
        assertEquals("b", h.account)
    }

    /** What a socket that did not open asks. */
    @Test
    fun theQuestionAfterARefusalHasThreeAnswers() = runTest {
        for ((cookies, unanswered, verdict) in listOf(
            Triple("a", false, IdentityVerdict.Same),
            Triple("b", false, IdentityVerdict.Changed),
            Triple(null, false, IdentityVerdict.Changed),
            Triple("a", true, IdentityVerdict.Unknown),
        )) {
            val h = Harness(this).signedIn()
            val credential = h.manager.authenticator.credential()!!
            h.cookies = cookies
            if (unanswered) h.status = { CookieStatus.Unknown("offline") }
            assertEquals(verdict, h.manager.authenticator.recheckIdentity(credential), "$cookies $unanswered")
            assertEquals(if (cookies == "a") "a" else cookies, h.account)
        }
        val bearer = Harness(this, SessionMode.BearerTokens).signedIn()
        bearer.calls.clear()
        assertEquals(IdentityVerdict.Unknown, bearer.manager.authenticator.recheckIdentity(bearer.manager.authenticator.credential()!!))
        assertTrue(bearer.calls.isEmpty())
    }

    @Test
    fun anIdentityChangeIsAnnouncedAndARotationIsNot() = runTest {
        val h = Harness(this).signedIn()
        var changes = 0
        backgroundScope.launch { h.manager.authenticator.identityChanges.collect { changes++ } }
        runCurrent()
        h.manager.recheck()
        runCurrent()
        assertEquals(0, changes)
        h.cookies = "b"
        h.manager.recheck()
        runCurrent()
        assertTrue(changes >= 1)
        assertEquals("b", h.manager.authenticator.caller()?.accountId)
    }

    private fun transport(h: Harness, wire: FakeTransport) = StapelTransport(
        NetworkDependencies(testEnvironment(), h.clock, SequentialIdGenerator()),
        NetworkConfig(expectedAccount = ExpectedAccount(services = mapOf("chat" to true))), authenticator = h.manager.authenticator, transport = wire,
    )

    private companion object {
        val WRITE = operation("write", "POST", OperationKind.Mutation)
        val READ = operation("read", "GET", OperationKind.Query)

        fun operation(id: String, method: String, kind: OperationKind): OperationSpec<Unit, String, TransportFailure> = OperationSpec(
            id = id, module = "chat", method = method, path = "/chat/api/v1/write", kind = kind, auth = AuthRequirement.Required,
            bodyEncoding = BodyEncoding.None, body = null, responseKind = ResponseKind.Json, success = mapOf(200 to String.serializer()),
            errors = object : ErrorDecoder<TransportFailure> {
                override fun domain(envelope: stapel.result.ErrorEnvelope): TransportFailure = TransportFailure.HttpStatus(envelope)

                override fun transport(failure: TransportFailure): TransportFailure = failure
            },
        )
    }
}
