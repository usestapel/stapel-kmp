package stapel.auth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.LoginResponse
import stapel.auth.api.model.TOTPChallengeResponse
import stapel.auth.api.model.TOTPChallengeResponseStatus
import stapel.auth.model.OtpChannel
import stapel.auth.model.TotpProof
import stapel.auth.presentation.ChallengeIntent
import stapel.auth.presentation.OtpSignInIntent
import stapel.auth.presentation.OtpSignInPresenter
import stapel.auth.presentation.OtpSignInState
import stapel.auth.presentation.PasswordSignInIntent
import stapel.auth.presentation.PasswordSignInPresenter
import stapel.auth.session.SessionChange
import stapel.auth.session.SignOutReason
import stapel.network.RefreshVerdict
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.session.RefreshOutcome
import stapel.session.SessionKind
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** An app moves a guest's data by [SessionChange.Merged]: it is said only when the server says so about this guest. */
@OptIn(ExperimentalCoroutinesApi::class)
class GuestMergeTest {
    /** The guest g1 is signed in, and [changes] hears what follows. */
    private class Guest(val f: Fixture, val changes: List<SessionChange>) {
        /** Each change as "what:whose". */
        val told: List<String>
            get() = changes.map {
                when (it) {
                    is SessionChange.SignedOut -> "out:${it.userId}:${it.reason}"
                    is SessionChange.SignedIn -> "in:${it.user.id}"
                    is SessionChange.Merged -> "merged:${it.fromGuestId}:${it.into.id}"
                    is SessionChange.Promoted -> "promoted:${it.user.id}"
                    is SessionChange.Switched -> "switched:${it.fromUserId}:${it.toUserId}"
                }
            }
    }

    private suspend fun TestScope.guest(id: String = "g1", refresher: TokenRefresher = TokenRefresher { RefreshOutcome.Transient("not scripted") }): Guest {
        val f = Fixture(this, refresher = refresher).start()
        f.auth.sessionImpl.adopt(session(id, AuthResponseStatus.Registered, guest = true))
        runCurrent()
        val changes = mutableListOf<SessionChange>()
        backgroundScope.launch { f.auth.session.changes.toList(changes) }
        runCurrent()
        return Guest(f, changes)
    }

    private val changeOfPerson = listOf("out:g1:${SignOutReason.AccountChanged}", "in:u1")

    private fun totpRequired() =
        FakeAnswer.Value(TOTPChallengeResponse(TOTPChallengeResponseStatus.TotpRequired, challengeToken = "ch-1", expiresIn = 300))

    @Test
    fun anotherAccountWithoutTheServersWordIsAChangeOfPerson() = runTest {
        for (status in listOf(AuthResponseStatus.LoggedIn, AuthResponseStatus.Registered, AuthResponseStatus.Modified)) {
            val g = guest()
            g.f.auth.sessionImpl.adopt(session("u1", status))
            runCurrent()
            assertEquals(changeOfPerson, g.told, "$status")
        }
    }

    @Test
    fun aPasswordAfterAGuestIsAChangeOfPerson() = runTest {
        val g = guest()
        g.f.transport.on(Ops.PASSWORD_LOGIN) { FakeAnswer.Value(session("u1", AuthResponseStatus.LoggedIn)) }
        PasswordSignInPresenter(g.f.auth, g.f.context).dispatch(PasswordSignInIntent.SignIn("alice", "pw"))
        runCurrent()
        assertEquals(changeOfPerson, g.told)
    }

    /** By e-mail and by phone the status of the answer decides. */
    @Test
    fun aCodeIsAMergeWhenItsAnswerSaysSo() = runTest {
        for (channel in OtpChannel.entries) for (merged in listOf(true, false)) {
            val g = guest()
            val answer = FakeAnswer.Value(session("u1", if (merged) AuthResponseStatus.Merged else AuthResponseStatus.LoggedIn))
            g.f.transport.on(Ops.EMAIL_VERIFY) { answer }
            g.f.transport.on(Ops.PHONE_VERIFY) { answer }
            assertIs<OtpSignInState.Done>(g.byCode(this, channel).state.value)
            assertEquals(if (merged) listOf("merged:g1:u1") else changeOfPerson, g.told, "$channel, merged: $merged")
        }
    }

    /** Neither the challenge nor the answer to the second step says whether the code merged the guest. */
    @Test
    fun aSecondStepIsNotReportedAsAMerge() = runTest {
        val g = guest()
        g.f.transport.on(Ops.EMAIL_VERIFY) { totpRequired() }
        g.f.transport.on(Ops.TOTP_VERIFY) { FakeAnswer.Value(session("u1", AuthResponseStatus.LoggedIn)) }
        val p = g.byCode(this, OtpChannel.Email)
        assertIs<OtpSignInState.Challenge>(p.state.value)
        assertEquals(emptyList(), g.told, "the guest is still signed in")
        p.dispatch(ChallengeIntent.SubmitTotp(TotpProof.Code("123456")))
        runCurrent()
        assertIs<OtpSignInState.Done>(p.state.value)
        assertEquals(changeOfPerson, g.told)
    }

    @Test
    fun theSameIdIsAPromotionWhateverTheStatus() = runTest {
        for (status in listOf(AuthResponseStatus.Registered, AuthResponseStatus.LoggedIn, AuthResponseStatus.Merged)) {
            val g = guest()
            g.f.auth.sessionImpl.adopt(session("G1", status, salt = "p"))
            runCurrent()
            assertEquals(listOf("promoted:G1"), g.told, "$status")
        }
    }

    /** The server merged g1; by the time it answers another guest is here, whose data is not u1's. */
    @Test
    fun aMergeOfAnotherGuestIsNotThisOnes() = runTest {
        val g = guest()
        g.f.transport.on(Ops.ME) { FakeAnswer.Failure(TransportFailure.Offline("down")) }
        g.f.auth.sessionImpl.signingIn<LoginResponse, StapelError>(
            {
                g.f.sessions.adopt(TokenPair(jwt("g2"), "r-g2"), SessionKind.Anonymous)
                StapelResult.Ok(session("u1", AuthResponseStatus.Merged))
            },
            g.f.auth.sessionImpl::complete,
        )
        runCurrent()
        assertEquals(listOf("out:g2:${SignOutReason.AccountChanged}", "in:u1"), g.told.filterNot { it.startsWith("switched") })
    }

    /** The app adopted g2 itself and its profile could not be read: the merge is g2's all the same, not g1's. */
    @Test
    fun theMergedGuestIsTheOneOfTheSession() = runTest {
        val g = guest()
        g.f.transport.on(Ops.ME) { FakeAnswer.Failure(TransportFailure.Offline("down")) }
        g.f.sessions.adopt(TokenPair(jwt("g2"), "r-g2"), SessionKind.Anonymous)
        runCurrent()
        g.f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.Merged))
        runCurrent()
        assertEquals(listOf("switched:g1:g2", "merged:g2:u1"), g.told)
    }

    /** The guest here is not named by its session, and the last known one is g1: nobody can say whose data it would be. */
    @Test
    fun aGuestWithoutAnIdIsNotReportedAsMerged() = runTest {
        val g = guest()
        g.f.transport.on(Ops.ME) { FakeAnswer.Failure(TransportFailure.Offline("down")) }
        g.f.sessions.adopt(TokenPair("opaque", "r-opaque"), SessionKind.Anonymous)
        runCurrent()
        assertNull(assertIs<SessionState.Anonymous>(g.f.sessions.state.value).accountId)
        g.f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.Merged))
        runCurrent()
        assertEquals("in:u1", g.told.last())
        assertEquals(emptyList(), g.told.filter { it.startsWith("merged") })
    }

    /** The code is checked while [meanwhile] runs, and the server answers that it merged the guest into [into]. */
    private suspend fun Guest.mergedWhile(into: String = "u1", meanwhile: suspend () -> Unit) {
        f.auth.sessionImpl.signingIn<LoginResponse, StapelError>(
            {
                meanwhile()
                delay(1)
                StapelResult.Ok(session(into, AuthResponseStatus.Merged))
            },
            f.auth.sessionImpl::complete,
        )
    }

    @Test
    fun aGuestSignedOutMeanwhileIsNotMerged() = runTest {
        val g = guest()
        g.mergedWhile { g.f.sessions.logout() }
        runCurrent()
        assertEquals(listOf("out:g1:${SignOutReason.UserRequested}", "in:u1"), g.told)
    }

    /** A new token is not a new guest. */
    @Test
    fun aTokenRefreshedMeanwhileKeepsTheMerge() = runTest {
        val g = guest(refresher = { RefreshOutcome.Rotated(TokenPair(jwt("g1", salt = "2"), "r-g1-2")) })
        g.mergedWhile { assertIs<RefreshVerdict.Refreshed>(g.f.sessions.refresh()) }
        runCurrent()
        assertEquals(listOf("merged:g1:u1"), g.told)
    }

    /** Both were asked for by g1 and both answers say "merged": the guest's data goes to the first account only. */
    @Test
    fun ofTwoSignInsAtOnceOneTakesTheGuest() = runTest {
        val g = guest()
        val second = CompletableDeferred<Unit>()
        launch { g.mergedWhile("u2") { second.await() } }
        launch { g.mergedWhile("u1") {} }
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("merged:g1:u1"), g.told)
        second.complete(Unit)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("merged:g1:u1", "out:u1:${SignOutReason.AccountChanged}", "in:u2"), g.told)
    }

    private fun Guest.byCode(scope: TestScope, channel: OtpChannel): OtpSignInPresenter {
        f.transport.on(Ops.EMAIL_REQUEST) { FakeAnswer.Value(sent) }
        f.transport.on(Ops.PHONE_REQUEST) { FakeAnswer.Value(sent) }
        val p = OtpSignInPresenter(f.auth, f.context)
        p.dispatch(OtpSignInIntent.RequestCode(channel, if (channel == OtpChannel.Email) "a@example.com" else "+12025550100"))
        scope.runCurrent()
        p.dispatch(OtpSignInIntent.SubmitCode("0000"))
        scope.runCurrent()
        return p
    }
}
