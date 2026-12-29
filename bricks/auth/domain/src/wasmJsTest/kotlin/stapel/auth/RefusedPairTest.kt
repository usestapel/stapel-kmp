package stapel.auth

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.error.AuthErrorReason
import stapel.auth.session.AuthState
import stapel.auth.session.SessionChange
import stapel.auth.session.SignOutReason
import stapel.result.StapelResult
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.platformTokenVault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@JsFun("() => { throw new DOMException('full', 'QuotaExceededError'); }")
private external fun throwInJavaScript()

/** A page in bearer mode whose vault does not take the pair: the sign-in is an error, and nobody is signed in. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RefusedPairTest {
    @Test
    fun aSignInOverThePlatformsVaultIsRefused() = runTest {
        val f = Fixture(this, vault = platformTokenVault(PlatformContext(), defaultDispatchers())).start()
        val changes = mutableListOf<SessionChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { f.auth.session.changes.toList(changes) }
        val outcome = f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        assertEquals(AuthErrorReason.Unsupported, assertIs<StapelResult.Err<*>>(outcome).error.let { it as stapel.auth.error.AuthError }.reason)
        testScheduler.runCurrent()
        assertEquals<AuthState>(AuthState.SignedOut(SignOutReason.StorageLost), f.auth.session.state.value)
        assertNull(f.sessions.accessToken())
        assertTrue(changes.isEmpty(), "nobody signed in or out: $changes")
    }

    /** The one that ended is the account that was signed in, not the one that never was. */
    @Test
    fun aRefusedSignInOverAnotherAccountTellsWhoseSessionEnded() = overAnother { error("the store is full") }

    /** As a store over the browser's own fails: a JavaScript error is no [Exception]. */
    @Test
    fun aJavaScriptErrorOfTheVaultIsARefusalToo() = overAnother { throwInJavaScript() }

    private fun overAnother(refuse: () -> Unit) = runTest {
        val kept = InMemoryTokenVault()
        var full = false
        val f = Fixture(this, vault = object : TokenVault by kept {
            override suspend fun write(session: StoredSession) {
                if (full) refuse()
                kept.write(session)
            }
        }).start()
        f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        val changes = mutableListOf<SessionChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { f.auth.session.changes.toList(changes) }
        full = true
        assertIs<StapelResult.Err<*>>(f.auth.sessionImpl.adopt(session("u2", AuthResponseStatus.LoggedIn)))
        testScheduler.runCurrent()
        assertEquals<List<SessionChange>>(listOf(SessionChange.SignedOut("u1", SignOutReason.StorageLost)), changes)
        assertNull(f.sessions.currentTokens())
    }
}
