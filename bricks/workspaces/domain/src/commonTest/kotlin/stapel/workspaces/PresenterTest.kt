package stapel.workspaces

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.workspaces.error.WorkspacesErrorReason
import stapel.workspaces.presentation.WorkspacesEffect
import stapel.workspaces.presentation.WorkspacesIntent
import stapel.workspaces.presentation.WorkspacesPresenter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

class PresenterTest {
    @Test
    fun aPickMovesAndSaysSoAndARefusalStaysOnScreen() = runTest {
        val f = Fixture(this)
        f.signIn()
        val presenter = WorkspacesPresenter(f.workspaces, f.context)
        val effects = mutableListOf<WorkspacesEffect>()
        backgroundScope.launch { presenter.effects.collect { effects += it } }
        f.settle()
        assertEquals("a", presenter.state.value.current?.id)
        presenter.dispatch(WorkspacesIntent.Select("b"))
        f.settle()
        assertEquals("b", presenter.state.value.current?.id)
        assertEquals("b", assertIs<WorkspacesEffect.Entered>(effects.single()).workspace.id)
        f.transport.on(Ops.PREFER) { FakeAnswer.Failure(TransportFailure.ConnectionFailed("test")) }
        presenter.dispatch(WorkspacesIntent.Select("c"))
        f.settle()
        assertEquals(WorkspacesErrorReason.Network, presenter.state.value.error?.reason)
        assertNull(presenter.state.value.switchingTo)
        assertEquals("b", presenter.state.value.current?.id)
        presenter.dispatch(WorkspacesIntent.DismissError)
        f.settle()
        assertNull(presenter.state.value.error)
    }

    @Test
    fun aBlankNameIsNotSentAndARefusedCreationIsShown() = runTest {
        val f = Fixture(this)
        f.signIn()
        val presenter = WorkspacesPresenter(f.workspaces, f.context)
        presenter.dispatch(WorkspacesIntent.Create("  "))
        f.settle()
        assertEquals(0, f.count(Ops.CREATE))
        f.transport.on(Ops.CREATE) { refusal("error.402.test_limit", 402) }
        presenter.dispatch(WorkspacesIntent.Create("Garden"))
        f.settle()
        assertEquals(WorkspacesErrorReason.LimitReached, presenter.state.value.error?.reason)
        assertFalse(presenter.state.value.creating)
        assertEquals("a", f.activeId)
    }
}
