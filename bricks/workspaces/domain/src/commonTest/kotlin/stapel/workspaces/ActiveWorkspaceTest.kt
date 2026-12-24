@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.workspaces

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.state.Resource
import stapel.session.SessionEnd
import stapel.session.SessionState
import stapel.testing.FakeAnswer
import stapel.workspaces.error.WorkspacesError
import stapel.workspaces.error.WorkspacesErrorReason
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.LinkOutcome
import stapel.workspaces.model.WorkspaceChange
import stapel.workspaces.model.WorkspaceChangeReason
import stapel.workspaces.model.WorkspaceList
import stapel.workspaces.model.WorkspaceRefusal
import stapel.workspaces.model.WorkspaceStanding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActiveWorkspaceTest {
    private val offline = FakeAnswer.Failure(TransportFailure.ConnectionFailed("test"))

    // ---------------------------------------------------------------- start

    @Test
    fun theServersChoiceIsActiveAndEveryRequestNamesIt() = runTest {
        val f = Fixture(this)
        f.preferred = "b"
        assertNull(f.wire.current(), "a workspace was named before anybody signed in")
        f.signIn()
        assertEquals("b", f.activeId)
        assertEquals("b", f.wire.current())
        assertEquals(listOf(WorkspaceChange(null, "b", WorkspaceChangeReason.Started)), f.changes)
    }

    @Test
    fun withoutAChoiceTheDefaultThenTheOldestIsActiveWhateverTheOrder() = runTest {
        val rows = listOf(row("z", "2026-03-01T00:00:00Z"), row("y", "2026-01-01T00:00:00Z"), row("x", "2026-01-01T00:00:00Z"))
        for (order in listOf(rows, rows.reversed())) {
            val f = Fixture(this)
            f.rows = order
            f.signIn()
            assertEquals("x", f.activeId)
        }
        val f = Fixture(this)
        f.rows = rows
        f.default = "z"
        f.signIn()
        assertEquals("z", f.activeId)
    }

    @Test
    fun noWorkspacesIsAStateAndNotAnError() = runTest {
        val f = Fixture(this)
        f.rows = emptyList()
        f.canCreate = true
        val shown = f.otherBrick()
        f.signIn()
        assertEquals(ActiveWorkspaceState.None(canCreate = true, isGuest = false), f.workspaces.active.value)
        assertNull(f.workspaces.access.value)
        assertEquals("tasks-of-null", shown.last(), "without a workspace a read still gets its answer")
    }

    @Test
    fun aListThatCannotBeReadFailsAndARetryStarts() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.LIST) { offline }
        f.signIn()
        assertEquals(WorkspacesErrorReason.Network, assertIs<ActiveWorkspaceState.Failed>(f.workspaces.active.value).error.reason)
        f.transport.on(Ops.LIST) { FakeAnswer.Value(f.answer()) }
        f.workspaces.refresh()
        f.settle()
        assertEquals("a", f.activeId)
    }

    @Test
    fun aHeldListPaintsBeforeTheServerAnswersAndTheServersChoiceWins() = runTest {
        val cache = Fixture.memoryCache(this)
        val f = Fixture(this, cache)
        f.preferred = "a"
        f.signIn()
        // The same account again, as after a restart; meanwhile another device chose "b".
        testScheduler.advanceTimeBy(60_000)
        f.preferred = "b"
        f.signIn(generation = 2)
        assertEquals("b", f.activeId)
        assertEquals(
            listOf(WorkspaceChange(null, "a", WorkspaceChangeReason.Started), WorkspaceChange("a", "b", WorkspaceChangeReason.ServerChoice)),
            f.changes.takeLast(2),
            "the held list was not used while the server was asked",
        )
    }

    // ---------------------------------------------------------------- switching

    @Test
    fun aPickIsWrittenToTheServerAndEverythingIsReadAgainInTheNewWorkspace() = runTest {
        val f = Fixture(this)
        f.signIn()
        val shown = f.otherBrick()
        assertIs<StapelResult.Ok<*>>(f.workspaces.select("b"))
        f.settle()
        assertEquals("b", f.preferred)
        assertEquals("b", f.activeId)
        assertEquals(listOf("loading", "tasks-of-a", "loading", "tasks-of-b"), shown)
        assertEquals(WorkspaceChange("a", "b", WorkspaceChangeReason.Selected), f.changes.last())
        assertEquals("b", assertIs<Resource.Ready<WorkspaceList>>(f.workspaces.list.value).data.preferredId)
    }

    @Test
    fun aRefusedPickChangesNothing() = runTest {
        val f = Fixture(this)
        f.signIn()
        f.transport.on(Ops.PREFER) { offline }
        val r = f.workspaces.select("b")
        assertEquals(WorkspacesErrorReason.Network, assertIs<StapelResult.Err<WorkspacesError>>(r).error.reason)
        assertEquals("a", f.activeId)
        assertEquals("a", f.wire.current())
        assertEquals(1, f.changes.size)
    }

    @Test
    fun pickingTheActiveOneAsksNothingTwice() = runTest {
        val f = Fixture(this)
        f.preferred = "a"
        f.signIn()
        f.workspaces.select("a")
        f.settle()
        assertEquals(0, f.count(Ops.PREFER))
        assertEquals(1, f.changes.size)
    }

    @Test
    fun theHostClosesWhatIsOpenWhileRequestsAlreadyNameTheNewWorkspace() = runTest {
        val f = Fixture(this)
        val seen = mutableListOf<String>()
        val handle = f.workspaces.onLeave { seen += "${it.from}>${it.to} on ${f.wire.current()}, shown ${f.activeId}" }
        f.workspaces.onLeave { error("a broken hook") }
        f.signIn()
        assertEquals(emptyList(), seen, "a start closed the page the app was opened on")
        f.workspaces.select("b")
        assertEquals(listOf("a>b on b, shown a"), seen)
        assertEquals("b", f.activeId, "a broken hook kept the person in the old workspace")
        handle.close()
        f.workspaces.select("c")
        assertEquals(1, seen.size)
    }

    @Test
    fun aLaterListDoesNotMoveThePerson() = runTest {
        val f = Fixture(this)
        f.preferred = "a"
        f.signIn()
        f.preferred = "c"
        f.workspaces.refresh()
        f.settle()
        assertEquals("a", f.activeId, "a choice made on another device pulled this one along")
    }

    @Test
    fun aCreatedWorkspaceIsEntered() = runTest {
        val f = Fixture(this)
        f.rows = emptyList()
        f.signIn()
        assertIs<StapelResult.Ok<*>>(f.workspaces.create("  Garden "))
        f.settle()
        assertEquals("new", f.activeId)
        assertEquals("new", f.preferred)
        assertEquals("Garden", assertIs<ActiveWorkspaceState.Active>(f.workspaces.active.value).workspace.name)
    }

    // ---------------------------------------------------------------- links

    @Test
    fun aLinkMovesThisWindowOnlyUntilAPick() = runTest {
        val f = Fixture(this)
        f.preferred = "a"
        f.signIn()
        assertIs<LinkOutcome.Opened>(f.workspaces.openFromLink("b"))
        assertEquals("b", f.wire.current(), "the linked page would open before the move")
        assertTrue(assertIs<ActiveWorkspaceState.Active>(f.workspaces.active.value).fromLink)
        assertEquals("a", f.preferred, "a link rewrote the person's choice")
        f.workspaces.refresh()
        f.settle()
        assertEquals("b", f.activeId)
        f.workspaces.select("a")
        assertEquals("a", f.activeId)
        assertEquals(0, f.count(Ops.PREFER), "the choice was already on the server")
        assertFalse(assertIs<ActiveWorkspaceState.Active>(f.workspaces.active.value).fromLink)
        f.workspaces.refresh()
        f.settle()
        assertEquals("a", f.activeId, "the link won over the person's pick at the next read")
    }

    @Test
    fun aLinkOpenedWhileTheSessionIsReadWaitsForIt() = runTest {
        val f = Fixture(this)
        val outcome = async { f.workspaces.openFromLink("c") }
        f.settle()
        assertFalse(outcome.isCompleted)
        f.signIn()
        assertIs<LinkOutcome.Opened>(outcome.await())
        assertEquals(listOf(WorkspaceChange(null, "c", WorkspaceChangeReason.Link)), f.changes, "the app passed through another workspace")
    }

    @Test
    fun aLinkOpenedSignedOutIsEnteredAtTheNextSignIn() = runTest {
        val f = Fixture(this)
        f.session.value = SessionState.Unauthenticated(null)
        f.settle()
        assertEquals(LinkOutcome.SignedOut, f.workspaces.openFromLink("c"))
        f.signIn()
        assertEquals("c", f.activeId)
    }

    @Test
    fun aLinkIntoAForeignWorkspaceSaysHowThePersonStandsAndMovesNothing() = runTest {
        val f = Fixture(this)
        f.signIn()
        assertEquals(LinkOutcome.NotAvailable(WorkspaceStanding.Suspended), f.workspaces.openFromLink("x"))
        assertEquals("a", f.activeId)
        assertEquals(1, f.changes.size)
        // Joined a moment ago: the server is asked before the link is refused.
        f.rows = f.rows + row("d")
        assertIs<LinkOutcome.Opened>(f.workspaces.openFromLink("d"))
    }

    // ---------------------------------------------------------------- access

    @Test
    fun aWorkspaceThatRefusesIsLeftForAnotherAndMarked() = runTest {
        val f = Fixture(this)
        f.preferred = "b"
        f.signIn()
        val shown = f.otherBrick()
        f.refuse("b", WorkspaceRefusal.NotAdmitted)
        assertEquals("a", f.activeId)
        assertEquals("tasks-of-a", shown.last())
        assertEquals(WorkspaceChange("b", "a", WorkspaceChangeReason.AccessLost), f.changes.last())
        assertEquals(mapOf("b" to WorkspaceRefusal.NotAdmitted), assertIs<Resource.Ready<WorkspaceList>>(f.workspaces.list.value).data.unavailable)
        f.refuse("a", WorkspaceRefusal.NotFound)
        f.refuse("c", WorkspaceRefusal.NotAdmitted)
        assertIs<ActiveWorkspaceState.None>(f.workspaces.active.value, "every workspace refused")
        assertNull(f.wire.current())
        f.workspaces.select("c")
        assertEquals("c", f.activeId, "a workspace that refused cannot be tried again")
    }

    @Test
    fun aSecondFactorKeepsThePersonThereWithoutDataUntilARefresh() = runTest {
        val f = Fixture(this)
        f.signIn()
        val shown = f.otherBrick()
        f.refuse("a", WorkspaceRefusal.SecondFactorRequired)
        assertEquals("a", assertIs<ActiveWorkspaceState.SecondFactorRequired>(f.workspaces.active.value).workspace.id)
        assertEquals("loading", shown.last(), "data of a workspace that asks for a second factor stayed on screen")
        assertFalse(f.workspaces.access.value!!.admitted)
        f.workspaces.refresh()
        f.settle()
        assertEquals("a", f.activeId)
        assertEquals("tasks-of-a", shown.last())
    }

    @Test
    fun aLateRefusalOfTheWorkspaceLeftIsIgnored() = runTest {
        val f = Fixture(this)
        f.signIn()
        f.workspaces.select("b")
        f.refuse("a", WorkspaceRefusal.NotAdmitted)
        assertEquals("b", f.activeId)
        assertTrue(assertIs<Resource.Ready<WorkspaceList>>(f.workspaces.list.value).data.unavailable.isEmpty())
    }

    @Test
    fun aWorkspaceGoneFromTheListIsLeft() = runTest {
        val f = Fixture(this)
        f.preferred = "b"
        f.signIn()
        f.rows = listOf(row("a"))
        f.preferred = null
        f.workspaces.refresh()
        f.settle()
        assertEquals(WorkspaceChange("b", "a", WorkspaceChangeReason.AccessLost), f.changes.last())
    }

    @Test
    fun capabilitiesFollowTheActiveWorkspace() = runTest {
        val f = Fixture(this)
        f.rows = listOf(row("a", role = "owner", capabilities = listOf("*")), row("b", capabilities = listOf("tasks.*", "members.view")))
        f.signIn()
        assertTrue(f.workspaces.access.value!!.can("members.manage"))
        f.workspaces.select("b")
        val access = f.workspaces.access.value!!
        assertEquals("member", access.role)
        assertTrue(access.can("tasks.edit") && access.can("members.view"))
        assertFalse(access.can("members.manage") || access.can("tasksother"))
    }

    // ---------------------------------------------------------------- session

    @Test
    fun aSignOutForgetsTheWorkspaceTheLinkAndTheData() = runTest {
        val f = Fixture(this)
        f.preferred = "a"
        f.signIn()
        f.workspaces.openFromLink("b")
        val shown = f.otherBrick()
        f.signOut()
        assertEquals("SignedOut", f.activeId)
        assertNull(f.wire.current())
        assertIs<Resource.Loading>(f.workspaces.list.value)
        assertEquals("tasks-of-null", shown.last())
        f.signIn(generation = 2)
        assertEquals("a", f.activeId, "a link's workspace outlived the session")
    }

    @Test
    fun anotherAccountStartsFromItsOwnListWithoutTheLastOnes() = runTest {
        val f = Fixture(this)
        f.preferred = "a"
        f.signIn("me")
        f.workspaces.openFromLink("b")
        f.rows = listOf(row("b"), row("other", "2025-01-01T00:00:00Z"))
        f.preferred = null
        // The browser's cookies changed hands: this session's hooks run, then the other one's state is published.
        f.signOut("me", SessionEnd.AccountChanged)
        f.signIn("you", generation = 2)
        assertEquals("other", f.activeId)
        // The same without a state in between.
        f.rows = listOf(row("mine"))
        f.signIn("third", generation = 3)
        assertEquals("mine", f.activeId)
    }

    @Test
    fun anUndeterminedSessionClearsNothing() = runTest {
        val f = Fixture(this)
        f.signIn()
        f.workspaces.openFromLink("b")
        f.session.value = SessionState.Undetermined
        f.settle()
        assertEquals("b", f.activeId)
        assertEquals("b", f.wire.current())
        f.session.value = SessionState.Authenticated(1, "me")
        f.settle()
        assertEquals("b", f.activeId)
        assertEquals(1, f.count(Ops.LIST))
    }

    @Test
    fun aSessionWithoutAnAccountIdStillHasItsWorkspaceAndASwitchReadsAgain() = runTest {
        val f = Fixture(this)
        f.session.value = SessionState.Authenticated(1, null)
        f.cache.setAccount(null)
        f.settle()
        val shown = f.otherBrick()
        f.workspaces.select("b")
        f.settle()
        assertEquals("b", f.activeId)
        assertEquals("tasks-of-b", shown.last())
        f.workspaces.refresh()
        f.settle()
        assertEquals("b", f.activeId)
    }
}
