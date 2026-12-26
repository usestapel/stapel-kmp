package stapel.gdpr

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.gdpr.ClosureServer.Companion.lost
import stapel.gdpr.ClosureServer.Companion.refusal
import stapel.gdpr.api.GdprApi
import stapel.gdpr.error.GdprErrorReason
import stapel.gdpr.internal.ClosureEngine
import stapel.gdpr.internal.ClosurePlace
import stapel.gdpr.internal.ClosureRecords
import stapel.gdpr.internal.ClosureWire
import stapel.result.StapelResult
import stapel.runtime.NoopLogger
import stapel.session.SessionEnd
import stapel.session.SignInIdentifier
import stapel.wire.ApiTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the sign-in screen is told of a closure, and cancelling it there. */
class CancellingTest {
    private fun rig(options: ClosureOptions = ClosureOptions(), block: suspend TestScope.(Rig) -> Unit) = runTest {
        val rig = Rig(this, options)
        try {
            block(rig)
        } finally {
            rig.kill()
        }
    }

    private suspend fun Rig.closed() {
        signIn()
        close()
        assertIs<ClosingState.Requested>(closing)
    }

    private suspend fun Rig.kept() = ClosureRecords(vault, NoopLogger).of("anna")?.token

    private val pending = SignInClosure.Pending(GRACE_END, canCancel = true)

    @Test
    fun theTokenOutlivesTheSignOutAndARestartAndCancelsWithoutASession() = rig { r ->
        r.closed()
        r.restart()
        assertEquals(SignInClosure.None, r.onSignIn, "shown to whoever opens the app")
        r.refuse(" Anna@Example.com ")
        assertEquals(pending, r.onSignIn)
        r.cancel()
        assertEquals(SignInClosure.Cancelled, r.onSignIn)
        assertNull(r.kept())
        val sent = r.server.cancels.single()
        assertEquals("closure-secret-anna", sent.header("X-Closure-Token"))
        assertNull(sent.header("Authorization"))
    }

    @Test
    fun aPhoneNumberIsFoundHoweverItIsWritten() = rig { r ->
        r.closed()
        r.restart()
        r.refuse(phone("+15550100 04"))
        assertEquals(pending, r.onSignIn)
    }

    @Test
    fun anotherAccountNeitherSeesNorUsesTheToken() = rig { r ->
        r.closed()
        r.signIn("boris")
        assertEquals(SignInClosure.None, r.onSignIn)
        r.cancel()
        r.closure.signInRefused(email("anna@example.com"))
        r.settle()
        assertEquals(SignInClosure.None, r.onSignIn, "shown to somebody who is signed in")
        r.cancel()
        assertEquals(0, r.server.cancels.size)
        r.sessions.sessionLost(SessionEnd.AccountDisabled)
        r.refuse("boris@example.com")
        assertEquals(SignInClosure.None, r.onSignIn)
        r.cancel()
        assertEquals(0, r.server.cancels.size)
        assertEquals("closure-secret-anna", r.kept(), "the token went with somebody else's session")
    }

    /** A guest is nobody yet: the sign-in is ahead of them, and so is what it says of a closure. */
    @Test
    fun aGuestIsToldAndCancels() = rig { r ->
        r.closed()
        r.guest()
        assertEquals(pending, r.onSignIn, "the guest session took the panel away")
        r.closure.dismissOnSignIn()
        r.refuse("anna@example.com")
        assertEquals(pending, r.onSignIn, "a guest's refused sign-in is not told")
        r.cancel()
        assertEquals(SignInClosure.Cancelled, r.onSignIn)
        assertNull(r.server.cancels.single().header("Authorization"), "the guest's token went along")
    }

    @Test
    fun aDismissedPanelComesBackWithTheRefusalAndCancelsNothing() = rig { r ->
        r.closed()
        r.closure.dismissOnSignIn()
        assertEquals(SignInClosure.None, r.onSignIn)
        r.cancel()
        assertEquals(0, r.server.cancels.size)
        r.refuse("anna@example.com")
        assertEquals(pending, r.onSignIn)
    }

    /** The same characters can be one account's phone and another's username. */
    @Test
    fun aNameIsFoundByItsKindToo() = rig { r ->
        r.names = { StapelResult.Ok(setOf(email("Anna@Example.com"), phone("+1 555 0100"), username("Anna"))) }
        r.closed()
        fun login(typed: String) = SignInIdentifier(SignInIdentifier.Kind.EmailOrUsername, typed)
        for ((typed, found) in listOf(
            username("15550100") to false, login("15550100") to false, email("15550100") to false, phone("1-555-0100") to true,
            username("anna") to false, login("anna") to false, login("Anna") to true, username(" Anna ") to true,
            login("ANNA@example.com") to true, email("anna@example.com") to true, username("anna@example.com") to false,
        )) {
            r.closure.dismissOnSignIn()
            r.refuse(typed)
            assertEquals(if (found) pending else SignInClosure.None, r.onSignIn, "$typed ${typed.value}")
        }
    }

    @Test
    fun aRefreshRefusedForAClosedAccountOffersItsClosure() = rig { r ->
        r.closed()
        r.closure.dismissOnSignIn()
        r.restart()
        r.server.statusAnswer = { lost() }
        r.signIn()
        assertEquals(SignInClosure.None, r.onSignIn)
        r.sessions.refresh(jwt("anna"))
        r.settle()
        assertEquals(SessionEnd.AccountDisabled, r.ends.last())
        assertEquals(pending, r.onSignIn)
    }

    @Test
    fun anAccountDisabledForAnotherReasonIsNotCalledClosing() = rig { r ->
        r.signIn()
        r.sessions.sessionLost(SessionEnd.AccountDisabled)
        r.settle()
        r.refuse("anna@example.com")
        assertEquals(SignInClosure.None, r.onSignIn)
    }

    @Test
    fun aRefusalThatIsNoLongerOnScreenTakesItsPanelAlong() = rig { r ->
        r.closed()
        r.restart()
        r.refuse("anna@example.com")
        r.refuse(typed = null)
        assertEquals(SignInClosure.None, r.onSignIn)
    }

    @Test
    fun aDoubleTapCancelsOnceAndALostAnswerIsNotAFailure() = rig { r ->
        r.closed()
        r.server.loseCancelAnswer = true
        r.held = "/cancel-close"
        r.hold = CompletableDeferred()
        r.cancel()
        r.cancel()
        assertEquals(pending.copy(cancelling = true), r.onSignIn)
        r.hold?.complete(Unit)
        r.settle()
        assertEquals(1, r.server.cancels.size)
        assertEquals(SignInClosure.Cancelled, r.onSignIn)
        assertNull(r.kept())
    }

    @Test
    fun aFailedCancellingKeepsTheTokenAndCanBeRepeated() {
        for ((answer, reason) in listOf(
            lost() to GdprErrorReason.Network,
            refusal(429, "error.429.throttled") to GdprErrorReason.RateLimited,
            refusal(500, "error.500.internal") to GdprErrorReason.Unavailable,
        )) {
            rig { r ->
                r.closed()
                r.server.cancelAnswer = { answer }
                r.cancel()
                val shown = assertIs<SignInClosure.Pending>(r.onSignIn, "$reason")
                assertEquals(reason, shown.error?.reason)
                assertTrue(shown.failed && shown.canCancel && !shown.cancelling)
                r.server.cancelAnswer = null
                r.cancel()
                assertEquals(SignInClosure.Cancelled, r.onSignIn)
            }
        }
    }

    @Test
    fun aTokenTheServerNoLongerTakesIsNotOffered() {
        for ((code, status, expected) in listOf(
            Triple("error.401.gdpr.closure_token_expired", 401, SignInClosure.TooLate),
            Triple("error.403.gdpr.account_closed", 403, SignInClosure.TooLate),
            Triple("error.401.gdpr.closure_token_invalid", 401, pending.copy(canCancel = false)),
        )) {
            rig { r ->
                r.closed()
                r.server.cancelAnswer = { refusal(status, code) }
                r.cancel()
                assertEquals(expected, r.onSignIn, code)
                assertNull(r.kept(), code)
            }
        }
    }

    @Test
    fun withoutATokenTheServerIsNotAskedAndTheHostIs() {
        var asked: ClosureSubject? = null
        var answer: HostCancelResult = HostCancelResult.Dismissed
        val host = object : HostClosureCancel {
            override suspend fun offer(subject: ClosureSubject) = HostClosureOffer(GRACE_END).takeIf { subject.accountId == "anna" || subject.identifier == email("anna@example.com") }
            override suspend fun cancel(subject: ClosureSubject): HostCancelResult = answer.also { asked = subject }
        }
        rig(ClosureOptions(cancellation = ClosureCancellation.Host(host))) { r ->
            r.closed()
            assertTrue("closure-secret" !in r.vault.writes.joinToString(), "the host cancels, and the token was kept")
            assertEquals(pending, r.onSignIn)
            r.restart()
            r.refuse("boris@example.com")
            assertEquals(SignInClosure.None, r.onSignIn)
            r.refuse("anna@example.com")
            assertEquals(pending, r.onSignIn)
            r.cancel()
            assertEquals(email("anna@example.com"), asked?.identifier)
            assertEquals(pending, r.onSignIn)
            answer = HostCancelResult.Failed()
            r.cancel()
            assertEquals(pending.copy(failed = true), r.onSignIn)
            answer = HostCancelResult.Cancelled
            r.cancel()
            assertEquals(SignInClosure.Cancelled, r.onSignIn)
            assertEquals(0, r.server.cancels.size)
        }
    }

    @Test
    fun aPageOnAnotherOriginSaysSoInsteadOfClosingWhatItCannotCancel() = rig { r ->
        fun engine(cancellation: ClosureCancellation, place: ClosurePlace) = ClosureEngine(
            r.koin.get<GdprApi>(), ClosureWire(r.koin.get<ApiTransport>(), ClosureAddresses()), ClosureRecords(r.vault, NoopLogger),
            ClosureOptions(cancellation = cancellation), r.sessions, null, place, backgroundScope, r.koin.get(), NoopLogger,
        )
        r.signIn()
        val page = ClosurePlace(browser = true, crossOrigin = true)
        val refused = engine(ClosureCancellation.DeviceToken(), page)
        assertEquals(ClosureAvailability.CrossOriginPage, refused.availability)
        refused.close(checkNotNull(refused.request()))
        r.settle()
        assertEquals(ClosingState.Failed(ClosingFailure.CrossOriginPage), refused.closing.value)
        assertEquals(0, r.server.closes.size)
        assertEquals(ClosureAvailability.Available(cancelOnlyWhileOpen = true), engine(ClosureCancellation.DeviceToken(allowedCrossOrigin = true), page).availability)
        assertEquals(ClosureAvailability.Available(cancelOnlyWhileOpen = true), engine(ClosureCancellation.DeviceToken(), ClosurePlace(browser = true, crossOrigin = false)).availability)
        val host = object : HostClosureCancel {
            override suspend fun offer(subject: ClosureSubject): HostClosureOffer? = null
            override suspend fun cancel(subject: ClosureSubject): HostCancelResult = HostCancelResult.Dismissed
        }
        assertEquals(ClosureAvailability.Available(), engine(ClosureCancellation.Host(host), page).availability)
    }

    @Test
    fun aDeviceThatIsLockedAtTheStartStillFindsTheClosureLater() = rig { r ->
        r.closed()
        r.vault.unreadable = true
        r.restart()
        r.refuse("anna@example.com")
        assertEquals(SignInClosure.None, r.onSignIn)
        r.vault.unreadable = false
        r.refuse("anna@example.com")
        assertEquals(pending, r.onSignIn)
    }
}
