package stapel.gdpr

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.koin.core.parameter.parametersOf
import stapel.gdpr.presentation.CloseAccountIntent
import stapel.gdpr.presentation.CloseAccountPresenter
import stapel.gdpr.presentation.SignInClosureIntent
import stapel.gdpr.presentation.SignInClosurePresenter
import stapel.mvi.PresenterContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PresenterTest {
    private fun rig(block: suspend TestScope.(Rig) -> Unit) = runTest {
        val rig = Rig(this)
        try {
            block(rig)
        } finally {
            rig.kill()
        }
    }

    @Test
    fun nothingIsSentWithoutAnAnswerToTheQuestion() = rig { r ->
        r.signIn()
        val presenter = r.koin.get<CloseAccountPresenter> { parametersOf(PresenterContext(backgroundScope)) }
        fun say(intent: CloseAccountIntent) {
            presenter.dispatch(intent)
            r.settle()
        }
        say(CloseAccountIntent.Confirm)
        say(CloseAccountIntent.Ask)
        assertTrue(presenter.state.value.asking)
        say(CloseAccountIntent.Decline)
        assertFalse(presenter.state.value.asking)
        say(CloseAccountIntent.Confirm)
        assertEquals(0, r.server.closes.size)
        say(CloseAccountIntent.Ask)
        r.signIn("boris")
        say(CloseAccountIntent.Confirm)
        assertEquals(0, r.server.closes.size, "asked about one account, closed another")
        say(CloseAccountIntent.Ask)
        presenter.dispatch(CloseAccountIntent.Confirm)
        say(CloseAccountIntent.Confirm)
        assertEquals(1, r.server.closes.size)
        assertIs<ClosingState.Requested>(presenter.state.value.closing)
        assertTrue(presenter.state.value.busy)
    }

    @Test
    fun theSignInScreenTellsWhatIsRefusedAndCancels() = rig { r ->
        r.signIn()
        r.close()
        r.restart()
        val presenter = r.koin.get<SignInClosurePresenter> { parametersOf(PresenterContext(backgroundScope)) }
        presenter.dispatch(SignInClosureIntent.Refused(email("anna@example.com")))
        r.settle()
        assertIs<SignInClosure.Pending>(presenter.state.value)
        assertFalse("anna" in SignInClosureIntent.Refused(email("anna@example.com")).toString())
        presenter.dispatch(SignInClosureIntent.Cancel)
        r.settle()
        assertEquals(SignInClosure.Cancelled, presenter.state.value)
        presenter.dispatch(SignInClosureIntent.Dismiss)
        r.settle()
        assertEquals(SignInClosure.None, presenter.state.value)
    }
}
