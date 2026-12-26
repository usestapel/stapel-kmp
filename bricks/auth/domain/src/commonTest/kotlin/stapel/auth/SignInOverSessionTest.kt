package stapel.auth

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.LogoutResponse
import stapel.auth.presentation.SignOutIntent
import stapel.auth.presentation.SignOutPresenter
import stapel.auth.presentation.SignOutState
import stapel.auth.session.AuthState
import stapel.auth.session.SessionChange
import stapel.auth.session.SignOutReason
import stapel.session.SessionKind
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Another account over a live session, and the app's question before a sign-out. */
@OptIn(ExperimentalCoroutinesApi::class)
class SignInOverSessionTest {
    private suspend fun TestScope.signedIn(config: AuthConfig = AuthConfig()): Fixture = Fixture(this, config).start().also {
        it.transport.on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
        it.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        runCurrent()
    }

    @Test
    fun theFormerAccountIsSaidToEndAndNoStateMixesTheTwo() = runTest {
        val f = signedIn()
        val changes = mutableListOf<SessionChange>()
        val states = mutableListOf<AuthState>()
        backgroundScope.launch { f.auth.session.changes.toList(changes) }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { f.auth.session.state.toList(states) }
        // Time for whoever looks at the state while u1's data is being removed.
        f.sessions.registerLogoutHook { kotlinx.coroutines.delay(100) }
        runCurrent()

        f.auth.sessionImpl.adopt(session("u2", AuthResponseStatus.LoggedIn))
        runCurrent()
        assertEquals(SessionChange.SignedOut("u1", SignOutReason.AccountChanged), changes.first())
        assertEquals("u2", assertIs<SessionChange.SignedIn>(changes.last()).user.id)
        assertEquals(2, changes.size, "$changes")
        assertEquals(0, f.calls(Ops.ME), "the profile came with the sign-in")
        val last = assertIs<AuthState.SignedIn>(f.auth.session.state.value)
        assertEquals("u2" to "u2", last.accountId to last.user?.id)
        for (s in states.filterIsInstance<AuthState.SignedIn>()) {
            assertTrue(s.user == null || s.user.id == s.accountId, "a state mixed two accounts: $s")
        }
    }

    /** An app that goes to its sign-in screen on [SessionChange.SignedOut] must not do so for a guest who becomes a member. */
    @Test
    fun aGuestWhoBecomesAMemberIsNotSaidToSignOut() = runTest {
        val f = Fixture(this).start()
        f.auth.sessionImpl.adopt(session("g1", AuthResponseStatus.Registered, guest = true))
        runCurrent()
        val changes = mutableListOf<SessionChange>()
        backgroundScope.launch { f.auth.session.changes.toList(changes) }
        runCurrent()
        f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.Merged))
        runCurrent()
        assertIs<SessionChange.Merged>(changes.single())
    }

    /** The app adopts a pair itself, past this library: the profile it held is the former account's. */
    @Test
    fun aPairTheAppAdoptsItselfLeavesNoFormerProfile() = runTest {
        val f = signedIn()
        val changes = mutableListOf<SessionChange>()
        backgroundScope.launch { f.auth.session.changes.toList(changes) }
        f.transport.on(Ops.ME) { FakeAnswer.Value(user("u2")) }
        runCurrent()
        f.sessions.adopt(TokenPair(jwt("u2"), "r-u2"), SessionKind.Authenticated)
        runCurrent()
        assertEquals(listOf<SessionChange>(SessionChange.Switched("u1", "u2")), changes)
        assertEquals("u2", assertIs<AuthState.SignedIn>(f.auth.session.state.value).user?.id)
    }

    @Test
    fun theSignOutScreenAsksTheAppAndANoLeavesTheSession() = runTest {
        for (intent in listOf(SignOutIntent.SignOut, SignOutIntent.SignOutEverywhere)) {
            var answer = false
            val f = signedIn(AuthConfig(confirmSignOut = { answer }))
            f.transport.on("auth_api_v1_sessions_destroy") { FakeAnswer.Value(Unit) }
            val p = SignOutPresenter(f.auth, f.context)
            p.dispatch(intent)
            runCurrent()
            assertEquals<SignOutState>(SignOutState.Idle, p.state.value)
            assertNull(f.auth.signOut())
            assertIs<SessionState.Authenticated>(f.sessions.state.value)
            assertEquals(emptyList(), f.transport.calls.map { it.first }, "something was sent")
            answer = true
            p.dispatch(intent)
            runCurrent()
            assertIs<SignOutState.Done>(p.state.value)
            assertIs<SessionState.Unauthenticated>(f.sessions.state.value)
        }
    }

    /** Nobody was signed in when the app was asked; the yes is about nobody. */
    @Test
    fun aYesAboutNobodyDoesNotSignOutWhoSignedInMeanwhile() = runTest {
        for (everywhere in listOf(false, true)) {
            lateinit var f: Fixture
            f = Fixture(
                this,
                AuthConfig(confirmSignOut = { true.also { f.sessions.adopt(TokenPair(jwt("u2"), "r-u2"), SessionKind.Authenticated) } }),
            ).start()
            f.transport.on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
            f.transport.on("auth_api_v1_sessions_destroy") { FakeAnswer.Value(Unit) }
            assertIs<SessionState.Unauthenticated>(f.sessions.state.value)
            assertNull(f.auth.signOut(everywhere))
            assertEquals("u2", assertIs<SessionState.Authenticated>(f.sessions.state.value).accountId)
            assertEquals(emptyList(), f.transport.calls.map { it.first })
        }
    }

    /** u1's profile, asked for before, is answered while u1's data is being removed. */
    @Test
    fun aProfileAnsweredDuringTheChangeDoesNotTakeThePlaceOfTheNext() = runTest {
        val f = signedIn()
        f.transport.on(Ops.ME) { FakeAnswer.Value(user("u1")) }
        val changes = mutableListOf<SessionChange>()
        backgroundScope.launch { f.auth.session.changes.toList(changes) }
        val hook = f.sessions.registerLogoutHook { f.auth.session.refreshUser() }
        runCurrent()
        f.auth.sessionImpl.adopt(session("u2", AuthResponseStatus.LoggedIn))
        hook.close()
        runCurrent()
        assertEquals(1, f.calls(Ops.ME))
        assertEquals("u2", assertIs<AuthState.SignedIn>(f.auth.session.state.value).user?.id)
        changes.clear()
        f.auth.sessionImpl.adopt(session("u3", AuthResponseStatus.LoggedIn))
        runCurrent()
        assertEquals(SessionChange.SignedOut("u2", SignOutReason.AccountChanged), changes.first())
    }

    /** The person said yes about u1; u2 took over while they were asked. */
    @Test
    fun aYesAboutOneAccountDoesNotSignOutTheNext() = runTest {
        lateinit var f: Fixture
        f = signedIn(AuthConfig(confirmSignOut = { true.also { f.sessions.adopt(TokenPair(jwt("u2"), "r-u2"), SessionKind.Authenticated) } }))
        // u2's profile, asked for while what u1 left behind is deleted.
        f.transport.on(Ops.ME) { FakeAnswer.Value(user("u2")) }
        f.auth.signOut()
        assertEquals("u2", assertIs<SessionState.Authenticated>(f.sessions.state.value).accountId)
        assertEquals(0, f.calls(Ops.LOGOUT))
    }
}
