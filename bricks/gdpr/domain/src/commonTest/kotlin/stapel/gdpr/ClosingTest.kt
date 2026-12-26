package stapel.gdpr

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.gdpr.ClosureServer.Companion.json
import stapel.gdpr.ClosureServer.Companion.lost
import stapel.gdpr.ClosureServer.Companion.refusal
import stapel.gdpr.error.GdprErrorReason
import stapel.gdpr.internal.ClosureRecord
import stapel.gdpr.internal.ClosureRecords
import stapel.gdpr.internal.ClosureWire
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.runtime.NoopLogger
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionState
import stapel.session.SignInIdentifier
import stapel.session.TokenPair
import stapel.wire.ApiTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ANNAS_TOKEN = "closure-secret-anna"

/** Closing: what is sent, what is kept, and how the session ends. */
class ClosingTest {
    private fun rig(options: ClosureOptions = ClosureOptions(), withNames: Boolean = true, block: suspend TestScope.(Rig) -> Unit) = runTest { withRig(options, withNames, block = block) }

    private suspend fun Rig.record() = ClosureRecords(vault, NoopLogger).of("anna")

    private val Rig.signedIn get() = (sessions.state.value as? SessionState.Authenticated)?.accountId

    @Test
    fun closingEndsTheSessionOnceAndShowsTheServersDate() = rig { r ->
        r.server.graceEndsAt = "2027-08-03T21:30:00Z"
        r.signIn()
        r.close()
        val date = kotlin.time.Instant.parse("2027-08-03T21:30:00Z")
        assertEquals(ClosingState.Requested(date), r.closing)
        assertEquals(SignInClosure.Pending(date, canCancel = true), r.onSignIn)
        assertEquals(listOf<SessionEnd>(SessionEnd.Logout), r.ends)
        assertIs<SessionState.Unauthenticated>(r.sessions.state.value)
        assertEquals(1, r.server.transport.requests.size, "something went on asking: ${r.server.transport.requests.map { it.url }}")
    }

    @Test
    fun theTokenIsKeptBeforeTheSessionEnds() = rig { r ->
        r.signIn()
        var kept: String? = null
        r.sessions.registerLogoutHook { kept = r.vault.text() }
        r.close()
        assertTrue(ANNAS_TOKEN in kept.orEmpty(), "the session ended before the token was kept")
    }

    @Test
    fun nothingIsClosedForAnotherSessionThanTheOneThatWasAsked() = rig { r ->
        assertNull(r.closure.request(), "nobody is signed in")
        r.signIn("anna")
        val asked = checkNotNull(r.closure.request())
        r.signIn("boris")
        assertFalse(r.closure.close(asked))
        r.settle()
        assertEquals(0, r.server.closes.size)
        assertEquals(ClosingState.Idle, r.closing)
    }

    @Test
    fun theCallsAreMadeAsTheAccountOrNotAtAll() = rig { r ->
        r.signIn("boris")
        val wire = ClosureWire(r.koin.get<ApiTransport>(), ClosureAddresses())
        wire.close("anna")
        wire.status("anna")
        assertEquals(0, r.server.transport.requests.size, "a call for one account went out as another")
    }

    @Test
    fun theHostsConfirmationDecides() = runTest {
        val said = mutableListOf<String>()
        for ((answer, expected) in listOf(
            ConfirmationResult.Dismissed to ClosingState.Idle,
            ConfirmationResult.Failed() to ClosingState.Failed(ClosingFailure.NotConfirmed),
            null to ClosingState.Failed(ClosingFailure.NotConfirmed),
        )) {
            withRig(ClosureOptions(confirmation = { said += it; answer ?: error("broken") })) { r ->
                r.signIn()
                r.close()
                assertEquals(expected, r.closing, "$answer")
                assertEquals(0, r.server.closes.size, "$answer")
                assertEquals("anna", r.signedIn)
                assertEquals("", r.vault.text())
            }
        }
        assertEquals(List(3) { "anna" }, said)
        val gate = CompletableDeferred<ConfirmationResult>()
        var questions = 0
        withRig(ClosureOptions(confirmation = { questions++; gate.await() })) { r ->
            r.signIn()
            r.close()
            r.close()
            assertEquals(1, questions, "a double tap asked the person twice")
            assertEquals(ClosingState.Confirming, r.closing)
            assertEquals(0, r.server.closes.size, "sent before the confirmation")
            gate.complete(ConfirmationResult.Confirmed)
            r.settle()
            assertIs<ClosingState.Requested>(r.closing)
        }
    }

    @Test
    fun aFreshSignInOfTheSameAccountConfirmsAndAnotherAccountDoesNot() = runTest {
        for (user in ClosureServer.USERS) {
            lateinit var rig: Rig
            withRig(ClosureOptions(confirmation = {
                rig.sessions.adopt(TokenPair(jwt(user), "fresh"), SessionKind.Authenticated)
                ConfirmationResult.Confirmed
            })) { r ->
                rig = r
                r.signIn("anna")
                r.close()
                assertEquals(if (user == "anna") 1 else 0, r.server.closes.size, user)
                if (user == "anna") {
                    assertIs<ClosingState.Requested>(r.closing)
                    assertNull(r.signedIn)
                } else {
                    assertEquals(ClosingState.Idle, r.closing)
                    assertEquals("boris", r.signedIn)
                }
            }
        }
    }

    @Test
    fun theHostsAddressesAreUsed() = runTest {
        val own = ClosureAddresses(
            close = ClosureAddress("accounts", "/accounts/api/v1/leave"), cancel = ClosureAddress("accounts", "/accounts/api/v1/stay"),
            status = ClosureAddress("accounts", "/accounts/api/v1/leaving"),
        )
        withRig(ClosureOptions(addresses = own)) { r ->
            r.signIn()
            r.server.transport.enqueueJson(202, r.server.dto("grace", ANNAS_TOKEN))
            r.close()
            r.server.transport.enqueueJson(200, r.server.dto("cancelled"))
            r.cancel()
            assertEquals(listOf("POST /accounts/api/v1/leave", "POST /accounts/api/v1/stay"), r.server.transport.requests.map { "${it.method} ${it.url.removePrefix("https://api.test")}" })
            assertEquals(SignInClosure.Cancelled, r.onSignIn)
        }
    }

    @Test
    fun aDoubleTapSendsOneRequest() = rig { r ->
        r.signIn()
        r.hold = CompletableDeferred()
        r.close()
        r.close()
        assertEquals(ClosingState.Closing, r.closing)
        r.hold?.complete(Unit)
        r.settle()
        r.close()
        assertEquals(1, r.server.closes.size)
        assertIs<ClosingState.Requested>(r.closing)
    }

    @Test
    fun aLostAnswerIsNotAFailure() = rig { r ->
        r.signIn()
        r.server.loseCloseAnswer = true
        r.close()
        assertEquals(ClosingState.Requested(null), r.closing)
        assertEquals(SignInClosure.Pending(null, canCancel = false), r.onSignIn)
        assertEquals(1, r.server.closes.size)
        assertEquals(1, r.ends.size)
    }

    @Test
    fun aRequestThatNeverArrivedIsAFailureThatCanBeRepeated() = rig { r ->
        r.signIn()
        r.server.closeAnswer = { lost() }
        r.close()
        assertEquals(ClosingState.Unconfirmed, r.closing)
        assertEquals("anna", r.signedIn)
        r.closure.recheck()
        r.settle()
        assertEquals(ClosingFailure.Network, assertIs<ClosingState.Failed>(r.closing).reason)
        assertNull(r.record())
        r.server.closeAnswer = null
        r.close()
        assertEquals(ClosingState.Requested(GRACE_END), r.closing)
    }

    /** The answer is lost at a gateway while the server is still at it: "no closure runs" is true only for now. */
    @Test
    fun aServerThatIsStillAtItDoesNotLoseTheClosure() = runTest {
        for (answer in listOf(lost(), refusal(504, "error.504.gateway_timeout"), refusal(408, "error.408.request_timeout"))) withRig { r ->
            r.signIn()
            r.server.closeAnswer = { answer }
            r.close()
            assertEquals(ClosingState.Unconfirmed, r.closing, "claimed that nothing was requested")
            assertFalse(checkNotNull(r.record()) { "forgot what was asked for" }.accepted)
            r.server.closeAnswer = null
            r.close()
            assertEquals(1, r.server.closes.size, "a repeated tap sent a second closure")
            assertEquals(ClosingState.Unconfirmed, r.closing)
            assertFalse(checkNotNull(r.record()) { "a repeated tap lost the first closure" }.accepted)
            r.server.start("anna")
            r.sessions.refresh(jwt("anna"))
            r.settle()
            assertEquals(SessionEnd.AccountDisabled, r.ends.last())
            assertEquals(SignInClosure.Pending(null, canCancel = false), r.onSignIn, "the person is not told")
        }
    }

    /** A wrapper in front of the service can answer 200 with something else. */
    @Test
    fun onlyAnAnswerThatSaysSoIsAClosure() = runTest {
        for (body in listOf("{}", """{"status":"cancelled"}""", """{"status":"cancelled","closure_token":"x"}""", "[]")) withRig { r ->
            r.signIn()
            r.server.closeAnswer = { json(200, body) }
            r.close()
            assertEquals("anna", r.signedIn, "signed out over $body")
            assertEquals(ClosingState.Unconfirmed, r.closing, body)
        }
        withRig { r ->
            r.signIn()
            r.server.closeAnswer = { r.server.start("anna"); json(200, "{}") }
            r.close()
            assertEquals(ClosingState.Requested(null), r.closing, "the state says that it runs")
        }
        withRig { r ->
            r.signIn()
            r.server.closeAnswer = { json(202, """{"closure_token":"$ANNAS_TOKEN"}""") }
            r.close()
            assertEquals(ANNAS_TOKEN, r.record()?.token, "a token is given for a closure only")
        }
    }

    @Test
    fun aNewSignInOfTheSameAccountLeavesNoClosingBehind() = rig { r ->
        r.signIn()
        val names = r.names
        val gate = CompletableDeferred<Unit>()
        r.names = { gate.await(); names(it) }
        r.close()
        assertEquals(ClosingState.Closing, r.closing)
        r.signIn()
        gate.complete(Unit)
        r.settle()
        assertEquals(0, r.server.closes.size)
        assertEquals(ClosingState.Idle, r.closing, "nothing runs, and the page says it does")
        r.hold = CompletableDeferred()
        r.server.closeAnswer = { refusal(409, "error.409.gdpr.legal_hold") }
        r.close()
        r.signIn()
        r.hold?.complete(Unit)
        r.settle()
        assertEquals(ClosingState.Idle, r.closing, "the refusal was for the former session, and the page says it still runs")
    }

    /** Storage that cannot be read is not empty: writing over it would lose somebody else's way to cancel. */
    @Test
    fun storageThatCannotBeReadIsNotWrittenOver() = runTest {
        for (breaks in listOf<(TestVault, Boolean) -> Unit>({ v, on -> v.unreadable = on }, { v, on -> v.readThrows = on })) withRig { r ->
            r.signIn("anna")
            r.close()
            breaks(r.vault, true)
            r.restart()
            r.signIn("boris")
            r.close()
            assertEquals(ClosingState.Failed(ClosingFailure.CannotKeepToken), r.closing)
            assertEquals(1, r.server.closes.size)
            breaks(r.vault, false)
            assertEquals(ANNAS_TOKEN, r.record()?.token, "somebody else's token was written over")
            r.close()
            assertIs<ClosingState.Requested>(r.closing)
            assertEquals(ANNAS_TOKEN, r.record()?.token)
        }
    }

    @Test
    fun recordsAreWrittenOnlyOverWhatWasRead() = rig { r ->
        val anna = ClosureRecord(ClosureRecords.digest("anna"), emptySet(), 0, accepted = true, token = ANNAS_TOKEN)
        ClosureRecords(r.vault, NoopLogger).put(anna)
        val records = ClosureRecords(r.vault, NoopLogger)
        r.vault.unreadable = true
        assertFalse(records.put(anna.copy(account = "other", token = null)))
        records.remove(anna.account)
        r.vault.unreadable = false
        assertTrue(records.put(anna.copy(account = "other", token = null)))
        assertEquals(ANNAS_TOKEN, r.record()?.token)
    }

    @Test
    fun withoutAnyAnswerNothingIsClaimedAndNothingIsSentTwice() = rig { r ->
        r.signIn()
        r.server.closeAnswer = { lost() }
        r.server.statusAnswer = { lost() }
        r.close()
        r.waitOut()
        assertEquals(ClosingState.Unconfirmed, r.closing)
        assertEquals("anna", r.signedIn)
        r.close()
        r.waitOut()
        assertEquals(1, r.server.closes.size, "asked again without knowing what became of the first request")
        assertEquals(ClosingState.Unconfirmed, r.closing)
        r.server.statusAnswer = { json(200, r.server.dto("grace")) }
        r.closure.recheck()
        r.settle()
        assertEquals(ClosingState.Requested(GRACE_END), r.closing)
        assertNull(r.signedIn)
        assertEquals(1, r.server.closes.size)
    }

    @Test
    fun aDeathBeforeTheAnswerIsKeptIsFoundOutAtTheNextStart() = rig { r ->
        r.signIn()
        r.hold = CompletableDeferred()
        r.close()
        assertEquals(1, r.server.closes.size)
        r.restart()
        assertEquals(1, r.server.closes.size, "the restart closed again")
        assertNull(r.signedIn)
        assertEquals(SignInClosure.Pending(null, canCancel = false), r.onSignIn, "the person is not told what they asked for")
        assertEquals(1, r.ends.size)
    }

    @Test
    fun aDeathBetweenKeepingTheTokenAndTheSignOutLosesNothing() = rig { r ->
        val token = r.server.start("anna")
        val name = ClosureRecords.nameDigests(email("anna@example.com")).single()
        ClosureRecords(r.vault, NoopLogger).put(ClosureRecord(ClosureRecords.digest("anna"), setOf(name), 0, accepted = true, token = token))
        r.signIn()
        assertNull(r.signedIn)
        assertEquals(SignInClosure.Pending(GRACE_END, canCancel = true), r.onSignIn)
        assertEquals(0, r.server.closes.size)
        r.cancel()
        assertEquals(SignInClosure.Cancelled, r.onSignIn)
    }

    @Test
    fun checkingAgainDoesNotLoseAKeptToken() = rig { r ->
        r.signIn()
        r.close()
        r.server.statusAnswer = { lost() }
        val token = checkNotNull(r.server.running.remove("anna"))
        r.signIn()
        r.waitOut()
        r.close()
        r.waitOut()
        assertEquals(ClosingState.Unconfirmed, r.closing)
        r.server.running["anna"] = token
        r.server.statusAnswer = null
        r.closure.recheck()
        r.settle()
        assertEquals(SignInClosure.Pending(GRACE_END, canCancel = true), r.onSignIn)
        assertEquals(token, r.record()?.token)
        assertEquals(1, r.server.closes.size)
    }

    @Test
    fun aTokenThatCannotBeKeptIsNotAskedFor() = rig { r ->
        r.signIn()
        r.vault.writesFail = { true }
        r.close()
        assertEquals(ClosingState.Failed(ClosingFailure.CannotKeepToken), r.closing)
        assertEquals(0, r.server.closes.size)
        assertEquals("anna", r.signedIn)
    }

    @Test
    fun storageThatFailsOnceDoesNotLoseTheToken() = rig { r ->
        r.signIn()
        var failed = false
        r.vault.writesFail = { r.vault.writes.size == 1 && !failed.also { failed = true } }
        r.close()
        assertTrue(ANNAS_TOKEN in r.vault.text())
    }

    @Test
    fun aClosureWithoutKnownNamesIsNotStartedAndSaysWhy() = runTest {
        fun broken(status: Int) = StapelResult.Err(TransportFailure.ServerFault(ErrorEnvelope(ErrorCode("error.$status.internal"), status)))
        for ((names, reason) in listOf(
            StapelResult.Err(TransportFailure.Offline("test")) to ClosingFailure.Network,
            broken(500) to ClosingFailure.Unavailable,
            StapelResult.Ok(emptySet<SignInIdentifier>()) to ClosingFailure.Other,
        )) withRig { r ->
            r.names = { names }
            r.signIn()
            r.close()
            assertEquals(reason, assertIs<ClosingState.Failed>(r.closing).reason)
            assertEquals(0, r.server.closes.size)
        }
    }

    @Test
    fun anAppWithoutNamesClosesAndCancelsWhileItRuns() = rig(withNames = false) { r ->
        assertEquals(ClosureAvailability.Available(cancelOnlyWhileOpen = true), r.closure.availability, "a later sign-in was promised")
        r.signIn()
        r.close()
        r.cancel()
        assertEquals(SignInClosure.Cancelled, r.onSignIn)
    }

    @Test
    fun aClosureThatRunsAndALegalHoldAndTheLimitHaveTheirOwnStates() = runTest {
        for ((answer, reason) in listOf(
            refusal(409, "error.409.gdpr.closure_already_pending") to ClosingFailure.AlreadyRunning,
            refusal(409, "error.409.gdpr.legal_hold") to ClosingFailure.LegalHold,
            refusal(429, "error.429.throttled") to ClosingFailure.RateLimited,
            refusal(503, "error.503.gdpr.closure_unavailable") to ClosingFailure.Unavailable,
            refusal(400, "error.400.bad_request") to ClosingFailure.Other,
        )) {
            withRig { r ->
                r.signIn()
                r.server.closeAnswer = { answer }
                if (reason == ClosingFailure.AlreadyRunning) r.server.statusAnswer = { json(200, r.server.dto("grace")) }
                r.close()
                val failed = assertIs<ClosingState.Failed>(r.closing, "$reason")
                assertEquals(reason, failed.reason)
                assertEquals(if (reason == ClosingFailure.AlreadyRunning) GRACE_END else null, failed.graceEndsAt)
                assertEquals("anna", r.signedIn, "$reason")
                assertNull(r.record(), "$reason")
                assertEquals(1, r.server.closes.size)
                r.closure.dismissFailure()
                assertEquals(ClosingState.Idle, r.closing)
            }
        }
    }

    @Test
    fun anAnswerThatCannotBeReadIsStillAClosure() = rig { r ->
        r.signIn()
        r.server.closeAnswer = { r.server.start("anna"); json(202, """{"closure_token":"$ANNAS_TOKEN","status":7,""") }
        r.close()
        assertIs<ClosingState.Requested>(r.closing)
        assertNull(r.signedIn)
        assertFalse(r.logger.contains(ANNAS_TOKEN))
    }

    @Test
    fun anAccountThatChangedMeanwhileIsLeftAloneAndTheTokenStaysTheFirstOnes() = rig { r ->
        r.signIn("anna")
        r.hold = CompletableDeferred()
        r.close()
        r.signIn("boris")
        r.hold?.complete(Unit)
        r.settle()
        assertEquals("boris", r.signedIn)
        assertEquals(ClosingState.Idle, r.closing)
        assertEquals(SignInClosure.None, r.onSignIn)
        assertEquals(ANNAS_TOKEN, r.record()?.token)
        r.sessions.logout()
        r.refuse("anna@example.com")
        assertEquals(SignInClosure.Pending(GRACE_END, canCancel = true), r.onSignIn)
    }

    @Test
    fun aClosureCancelledElsewhereIsForgottenAtTheNextSignIn() = rig { r ->
        r.signIn()
        r.close()
        r.server.running.clear()
        r.server.cancelled += "anna"
        r.signIn()
        assertEquals("anna", r.signedIn)
        assertNull(r.record())
        assertEquals(SignInClosure.None, r.onSignIn)
        assertEquals(ClosingState.Idle, r.closing)
        val asked = r.server.statuses.last()
        assertEquals(ANNAS_TOKEN, asked.header("X-Closure-Token"))
        assertNull(asked.header("Authorization"), "the token went out with a session that may be somebody else's")
        r.close()
        assertEquals(2, r.server.closes.size)
    }

    @Test
    fun theTokenIsWrittenNowhereElse() = rig { r ->
        r.signIn()
        r.close()
        r.server.cancelAnswer = { refusal(500, "error.500.internal") }
        r.cancel()
        r.refuse("anna@example.com")
        assertTrue(r.logger.records.isNotEmpty())
        assertFalse(r.logger.contains(ANNAS_TOKEN), "the log has the token")
        assertFalse(r.logger.contains("anna"), "the log names the account")
        assertFalse(ANNAS_TOKEN in "${r.record()} ${r.closing} ${r.onSignIn} ${r.closure.request()}")
        assertFalse("anna" in r.vault.text().replace(ANNAS_TOKEN, ""), "the record names the account")
        assertNull(r.server.closes.single().header("X-Closure-Token"))
        assertEquals(GdprErrorReason.Unavailable, (r.onSignIn as? SignInClosure.Pending)?.error?.reason ?: GdprErrorReason.Unavailable)
    }
}
