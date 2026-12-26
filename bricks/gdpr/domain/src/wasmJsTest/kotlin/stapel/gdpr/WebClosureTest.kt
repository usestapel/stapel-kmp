package stapel.gdpr

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.session.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** `gdprModule()` as a page gets it, nothing pinned: the tests' page is `http://localhost:<port>`. */
class WebClosureTest {
    private fun rig(options: ClosureOptions = ClosureOptions(), api: String = "https://api.test/", block: suspend TestScope.(Rig) -> Unit) = runTest { withRig(options, place = Place.Platform, api = api, block = block) }

    private val whileOpen = ClosureAvailability.Available(cancelOnlyWhileOpen = true)

    /** The server does not list `X-Closure-Token` in its CORS answer: what could not be cancelled is not begun. */
    @Test
    fun anApiOnAnotherOriginClosesNothingAndSaysSo() = rig { r ->
        assertEquals(ClosureAvailability.CrossOriginPage, r.closure.availability)
        r.signIn()
        r.close()
        assertEquals(ClosingState.Failed(ClosingFailure.CrossOriginPage), r.closing)
        assertEquals(0, r.server.transport.requests.size)
        assertIs<SessionState.Authenticated>(r.sessions.state.value)
    }

    @Test
    fun anApiOnThePagesOriginOrOneThatAllowsTheHeaderClosesAndCancelsUntilThePageIsLeft() = runTest {
        for ((options, api) in listOf(
            ClosureOptions() to pageOrigin() + "/",
            ClosureOptions(cancellation = ClosureCancellation.DeviceToken(allowedCrossOrigin = true)) to "https://api.test/",
        )) withRig(options, place = Place.Platform, api = api) { r ->
            assertEquals(whileOpen, r.closure.availability, api)
            r.signIn()
            r.close()
            assertEquals(ClosingState.Requested(GRACE_END), r.closing, api)
            r.closure.dismissOnSignIn()
            r.refuse("anna@example.com")
            assertEquals(SignInClosure.Pending(GRACE_END, canCancel = true), r.onSignIn, api)
            r.cancel()
            assertEquals(SignInClosure.Cancelled, r.onSignIn, api)
        }
    }

    /** A browser has no storage that scripts cannot read: a reload forgets the closure, as the person was told. */
    @Test
    fun aReloadForgetsTheToken() = rig(api = pageOrigin() + "/") { r ->
        r.signIn()
        r.close()
        assertIs<ClosingState.Requested>(r.closing)
        r.restart()
        r.refuse("anna@example.com")
        assertEquals(SignInClosure.None, r.onSignIn)
        assertEquals(0, r.server.cancels.size)
    }
}

@JsFun("() => window.location.origin")
private external fun pageOrigin(): String
