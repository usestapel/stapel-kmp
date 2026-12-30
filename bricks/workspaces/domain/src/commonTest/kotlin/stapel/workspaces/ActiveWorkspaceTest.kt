@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.workspaces

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import stapel.cache.ManagedStapelCache
import stapel.cache.Refetch
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.state.Resource
import stapel.session.SessionEnd
import stapel.session.SessionState
import stapel.testing.FakeAnswer
import stapel.testing.virtualTimeClock
import stapel.wire.KeyPattern
import stapel.wire.WireJson
import stapel.workspaces.error.WorkspacesError
import stapel.workspaces.error.WorkspacesErrorReason
import stapel.workspaces.internal.listSpec
import stapel.workspaces.api.model.PreferredWorkspaceResponse
import stapel.workspaces.model.Workspace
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

    @Test
    fun aGuestWhoRegistersGetsTheMembersListAtOnce() = runTest {
        val f = Fixture(this)
        f.rows = emptyList()
        f.guest = true
        f.session.value = SessionState.Anonymous(1, "me")
        f.cache.setAccount("me")
        f.settle()
        assertEquals(ActiveWorkspaceState.None(canCreate = false, isGuest = true), f.workspaces.active.value)

        // The account keeps its id; the guest's list is a second old.
        testScheduler.advanceTimeBy(1_000)
        f.guest = false
        f.rows = listOf(row("a"))
        f.signIn(generation = 2)
        assertEquals(2, f.count(Ops.LIST), "the guest's list is not the member's")
        assertEquals("a", f.activeId)
        testScheduler.advanceTimeBy(1_000)
        f.settle()
        assertEquals(2, f.count(Ops.LIST), "asked once a session")
    }

    @Test
    fun aListTheGuestAskedForIsNotTheMembersEither() = runTest {
        val f = Fixture(this)
        f.rows = emptyList()
        f.guest = true
        val gate = f.hold(Ops.LIST)
        f.session.value = SessionState.Anonymous(1, "me")
        f.cache.setAccount("me")
        f.settle()

        f.guest = false
        f.rows = listOf(row("a"))
        f.letThrough(Ops.LIST)
        f.signIn(generation = 2)
        gate.complete(Unit)
        f.settle()
        assertEquals("a", f.activeId)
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
    fun pickingTheActiveOneStillTellsTheServerAndMovesNothing() = runTest {
        val f = Fixture(this)
        f.preferred = "a"
        f.signIn()
        f.workspaces.select("a")
        f.settle()
        assertEquals(1, f.count(Ops.PREFER), "the server was not told; another device may have changed the choice")
        assertEquals(1, f.changes.size)
    }

    @Test
    fun theHostClosesWhatIsOpenWhileRequestsStillNameTheOldWorkspace() = runTest {
        val f = Fixture(this)
        val seen = mutableListOf<String>()
        val handle = f.workspaces.onLeave { seen += "${it.from}>${it.to} on ${f.wire.current()}, shown ${f.activeId}" }
        f.workspaces.onLeave { error("a broken hook") }
        f.signIn()
        assertEquals(emptyList(), seen, "a start closed the page the app was opened on")
        f.workspaces.select("b")
        assertEquals(listOf("a>b on a, shown a"), seen, "what a closing screen still sends went out as the next workspace")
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
        assertEquals(1, f.count(Ops.PREFER))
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

    private val Fixture.listed: WorkspaceList get() = assertIs<Resource.Ready<WorkspaceList>>(workspaces.list.value).data

    @Test
    fun aSuspendedWorkspaceStaysListedWithItsReasonUntilItIsLifted() = runTest {
        val f = Fixture(this)
        f.signIn()
        // The server lists no suspended membership.
        f.rows = listOf(row("b"), row("c"))
        f.refuse("a", WorkspaceRefusal.Suspended("no_mfa"))
        assertEquals("b", f.activeId)
        assertEquals(listOf("b", "c", "a"), f.listed.items.map { it.id }, "a suspended workspace vanished without a word")
        assertEquals(mapOf<String, WorkspaceRefusal>("a" to WorkspaceRefusal.Suspended("no_mfa")), f.listed.unavailable)

        f.transport.on(Ops.PREFER) { refusal("error.404.workspace_not_found", 404) }
        val error = assertIs<StapelResult.Err<WorkspacesError>>(f.workspaces.select("a")).error
        assertEquals("error.403.membership_suspended" to "no_mfa", error.code.value to error.params["reason"])
        assertEquals("b", f.activeId)

        f.transport.on(Ops.PREFER) { FakeAnswer.Value(PreferredWorkspaceResponse("a")) }
        f.rows = listOf(row("a"), row("b"), row("c"))
        f.preferred = "a"
        val gate = f.hold(Ops.LIST)
        assertIs<StapelResult.Ok<Workspace>>(f.workspaces.select("a"))
        f.settle()
        assertEquals(listOf("b", "c", "a"), f.listed.items.map { it.id }, "listed twice until the server's list comes")
        gate.complete(Unit)
        f.settle()
        assertEquals("a", f.activeId, "the suspension was lifted and the person cannot come back")
        assertEquals(listOf("a", "b", "c"), f.listed.items.map { it.id })
        assertEquals(emptyMap(), f.listed.unavailable)
    }

    @Test
    fun aRefreshForgetsASuspendedWorkspaceTheServerListsNoMore() = runTest {
        val f = Fixture(this)
        f.signIn()
        f.rows = listOf(row("b"))
        f.refuse("a", WorkspaceRefusal.Suspended(null))
        f.workspaces.refresh()
        f.settle()
        assertEquals(listOf("b"), f.listed.items.map { it.id })
    }

    @Test
    fun aRefusedActionLeavesThePersonThereUnlessTheListSaysOtherwise() = runTest {
        val f = Fixture(this)
        f.signIn()
        val asked = f.count(Ops.LIST)
        f.refuse("a", WorkspaceRefusal.NotAdmitted, certain = false)
        assertEquals("a", f.activeId, "an administrator refused one action lost the workspace")
        assertEquals(emptyMap(), f.listed.unavailable)
        assertEquals(asked + 1, f.count(Ops.LIST))
        f.rows = listOf(row("b"), row("c"))
        f.refuse("a", WorkspaceRefusal.NotAdmitted, certain = false)
        assertEquals("b", f.activeId)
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

    @Test
    fun theOldWorkspacesDataIsDeletedAndNothingIsReadBeforeTheNewOneIsOpen() = runTest {
        val stores = KeptStores()
        val f = Fixture(this, Fixture.memoryCache(this, stores))
        f.signIn()
        val shown = f.otherBrick()
        assertEquals(listOf("a"), stores.workspaces())
        // While the host closes the old workspace's screens nothing may be read or kept in it.
        val handle = f.workspaces.onLeave { f.settle(); shown += "closing" }
        f.workspaces.select("b")
        handle.close()
        f.settle()
        assertEquals(listOf("b"), stores.workspaces(), "the data of a workspace left stayed on the device")
        assertEquals(listOf("loading", "tasks-of-a", "loading", "closing", "tasks-of-b"), shown)
    }

    // ---------------------------------------------------------------- a move that fails

    @Test
    fun aWipeThatFailsDoesNotKeepThePersonAndIsDoneAtTheNextMove() = runTest {
        val stores = KeptStores()
        val f = Fixture(this, Fixture.memoryCache(this, stores))
        f.signIn()
        val shown = f.otherBrick()
        stores.onDestroy = { error("the file is locked") }
        assertIs<StapelResult.Ok<*>>(f.workspaces.select("b"))
        f.settle()
        assertEquals("b", f.activeId)
        assertEquals("b", f.wire.current())
        assertEquals("tasks-of-b", shown.last())
        assertEquals(listOf("a", "b"), stores.workspaces())
        stores.onDestroy = {}
        f.workspaces.select("c")
        f.settle()
        assertEquals(listOf("c"), stores.workspaces())
    }

    @Test
    fun aWipeHookThatThrowsDoesNotKeepThePersonAndRunsAgainAtTheNextMove() = runTest {
        val stores = KeptStores()
        val f = Fixture(this, Fixture.memoryCache(this, stores))
        var broken = true
        var ran = 0
        f.cache.addWipeHook { if (broken) error("a broken hook") else ran++ }
        f.signIn()
        f.otherBrick()
        f.workspaces.select("b")
        assertEquals("b" to "b", f.activeId to f.wire.current())
        broken = false
        // Back to where nothing is left to delete but what the hook clears.
        stores.onDestroy = {}
        f.workspaces.select("a")
        assertEquals("a", f.activeId)
        assertTrue(ran > 0)
    }

    @Test
    fun aLeaveHookThatThrowsACancellationOrAnErrorDoesNotStopTheMoveNorWhatFollows() = runTest {
        for (thrown in listOf(CancellationException("a job of the hook's own"), AssertionError("a bug"))) {
            val f = Fixture(this)
            f.signIn()
            val shown = f.otherBrick()
            f.workspaces.onLeave { throw thrown }
            assertIs<StapelResult.Ok<*>>(f.workspaces.select("b"))
            f.settle()
            assertEquals("b" to "b", f.activeId to f.wire.current(), "$thrown")
            assertEquals("tasks-of-b", shown.last())
            // The collectors of refusals and of the session are still there.
            f.refuse("b", WorkspaceRefusal.NotAdmitted)
            assertEquals("a", f.activeId, "$thrown ended the reading of refusals")
            f.signOut()
            assertEquals("SignedOut", f.activeId, "$thrown ended the following of the session")
        }
    }

    @Test
    fun aRefusalThatCouldNotBeHandledDoesNotEndTheReadingOfTheNextOnes() = runTest {
        var broken = true
        val inner = Fixture.memoryCache(this)
        val cache = object : ManagedStapelCache by inner {
            override suspend fun invalidate(pattern: KeyPattern, refetch: Refetch): Int = if (broken) error("a broken store") else inner.invalidate(pattern, refetch)
        }
        val f = Fixture(this, cache)
        f.signIn()
        f.refuse("a", WorkspaceRefusal.NotAdmitted)
        assertEquals("b", f.activeId)
        broken = false
        f.refuse("b", WorkspaceRefusal.NotAdmitted)
        assertEquals("c", f.activeId, "nobody reads refusals any more")
    }

    @Test
    fun aWorkspaceWhoseStorageDoesNotOpenIsWorkedInWithoutIt() = runTest {
        val stores = KeptStores()
        val f = Fixture(this, Fixture.memoryCache(this, stores))
        f.signIn()
        val shown = f.otherBrick()
        stores.onOpen = { if (it.isWorkspace) error("no space left") }
        f.workspaces.select("b")
        f.settle()
        assertEquals("b" to "b", f.activeId to f.wire.current())
        assertEquals("tasks-of-b", shown.last())
        stores.onOpen = {}
        f.workspaces.select("a")
        f.settle()
        assertEquals("a" to "a", f.activeId to f.wire.current())
        assertEquals(listOf("a"), stores.workspaces())
    }

    @Test
    fun aCacheWithoutWorkspacesIsAnErrorAndNoRequestNamesOne() = runTest {
        val f = Fixture(this, StapelCache(StapelCacheConfig(json = WireJson, scope = backgroundScope, clock = virtualTimeClock())))
        f.signIn()
        assertIs<ActiveWorkspaceState.Failed>(f.workspaces.active.value, "two workspaces would share one cache")
        assertNull(f.wire.current())
        f.signOut()
        assertEquals("SignedOut", f.activeId)
    }

    // ---------------------------------------------------------------- things at once

    @Test
    fun ofTwoPicksTheLastWinsHereAndOnTheServer() = runTest {
        val f = Fixture(this)
        f.signIn()
        val gate = f.hold(Ops.PREFER)
        val first = async { f.workspaces.select("b") }
        f.settle()
        val second = async { f.workspaces.select("c") }
        f.settle()
        assertEquals("a", f.activeId)
        gate.complete(Unit)
        assertIs<StapelResult.Ok<*>>(first.await())
        assertIs<StapelResult.Ok<*>>(second.await())
        f.settle()
        assertEquals("c" to "c", f.activeId to f.wire.current())
        assertEquals("c", f.preferred)
        assertEquals("c", assertIs<Resource.Ready<WorkspaceList>>(f.workspaces.list.value).data.preferredId)
    }

    @Test
    fun aRefreshWhileAPickIsWrittenDoesNotUndoIt() = runTest {
        val f = Fixture(this)
        f.preferred = "a"
        f.signIn()
        // Asked before the pick, answered after it.
        val list = f.hold(Ops.LIST)
        f.workspaces.refresh()
        f.settle()
        val pick = f.hold(Ops.PREFER)
        val picked = async { f.workspaces.select("b") }
        f.settle()
        f.workspaces.refresh()
        f.settle()
        assertEquals("a", f.activeId)
        pick.complete(Unit)
        picked.await()
        assertEquals("b", f.activeId)
        list.complete(Unit)
        f.settle()
        assertEquals("b", f.activeId)
        assertEquals("b", assertIs<Resource.Ready<WorkspaceList>>(f.workspaces.list.value).data.preferredId, "an answer from before the pick came back as the choice")
    }

    @Test
    fun aListAskedForBeforeAWorkspaceWasCreatedDoesNotTakeItAway() = runTest {
        val f = Fixture(this)
        f.preferred = "a"
        f.signIn()
        val gate = f.hold(Ops.LIST)
        f.workspaces.refresh()
        f.settle()
        assertIs<StapelResult.Ok<*>>(f.workspaces.create("Garden"))
        assertEquals("new", f.activeId)
        gate.complete(Unit)
        f.settle()
        assertEquals("new", f.activeId, "an older list moved the person out of what they just created")
        val held = assertIs<Resource.Ready<WorkspaceList>>(f.workspaces.list.value).data
        assertEquals("new", held.preferredId)
        assertEquals(listOf("a", "b", "c", "new"), held.items.map { it.id })
        assertTrue(f.changes.none { it.reason == WorkspaceChangeReason.AccessLost })
    }

    @Test
    fun aSlowerPickDoesNotUndoALaterLink() = runTest {
        val f = Fixture(this)
        f.signIn()
        val gate = f.hold(Ops.PREFER)
        val picked = async { f.workspaces.select("b") }
        f.settle()
        assertIs<LinkOutcome.Opened>(f.workspaces.openFromLink("c"))
        gate.complete(Unit)
        assertIs<StapelResult.Ok<*>>(picked.await())
        f.settle()
        assertEquals("c", f.activeId, "the linked page is open and the app went elsewhere")
        assertEquals("b", assertIs<Resource.Ready<WorkspaceList>>(f.workspaces.list.value).data.preferredId, "the pick is kept")
        assertTrue(assertIs<ActiveWorkspaceState.Active>(f.workspaces.active.value).fromLink)
    }

    @Test
    fun ofTwoLinksWaitingForTheSessionTheLastIsOpenedAndTheFirstSaysSo() = runTest {
        val f = Fixture(this)
        val first = async { f.workspaces.openFromLink("b") }
        f.settle()
        val second = async { f.workspaces.openFromLink("c") }
        f.settle()
        f.signIn()
        assertEquals(LinkOutcome.Superseded, first.await())
        assertIs<LinkOutcome.Opened>(second.await())
        assertEquals("c", f.activeId)
        assertEquals(1, f.changes.size)
    }

    // ---------------------------------------------------------------- links that fail

    @Test
    fun aLinkThatFailedOfflineIsForgottenAndTheOneBeforeItStays() = runTest {
        val f = Fixture(this)
        f.preferred = "a"
        f.signIn()
        f.workspaces.openFromLink("b")
        f.transport.on(Ops.LIST) { offline }
        assertIs<LinkOutcome.Failed>(f.workspaces.openFromLink("d"))
        assertTrue(assertIs<ActiveWorkspaceState.Active>(f.workspaces.active.value).fromLink)
        f.rows = f.rows + row("d")
        f.transport.on(Ops.LIST) { FakeAnswer.Value(f.answer()) }
        f.workspaces.refresh()
        f.settle()
        assertEquals("b", f.activeId, "a link that was answered with an error was followed later")
        assertTrue(assertIs<ActiveWorkspaceState.Active>(f.workspaces.active.value).fromLink, "the failed link ended the earlier one")
    }

    @Test
    fun aLinkThatFailedBeforeAnyListIsForgottenToo() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.LIST) { offline }
        f.signIn()
        assertIs<LinkOutcome.Failed>(f.workspaces.openFromLink("c"))
        f.transport.on(Ops.LIST) { FakeAnswer.Value(f.answer()) }
        f.workspaces.refresh()
        f.settle()
        assertEquals("a", f.activeId)
    }

    @Test
    fun aSignedOutLinkOfOnePersonMovesAnotherOnlyIfTheyBelongThere() = runTest {
        val f = Fixture(this)
        f.signIn("me")
        f.signOut("me")
        assertEquals(LinkOutcome.SignedOut, f.workspaces.openFromLink("c"))
        f.rows = listOf(row("other"), row("mine", "2025-01-01T00:00:00Z"))
        f.signIn("you", generation = 2)
        assertEquals("mine", f.activeId)
        // Invited there later: the old link is not a reason to go.
        f.rows = f.rows + row("c")
        f.workspaces.refresh()
        f.settle()
        assertEquals("mine", f.activeId)
        assertFalse(assertIs<ActiveWorkspaceState.Active>(f.workspaces.active.value).fromLink)
    }

    // ---------------------------------------------------------------- refusals of another time or place

    @Test
    fun aRefusalOfAnEarlierStayIsDropped() = runTest {
        val f = Fixture(this)
        f.signIn()
        val before = f.wire.visit
        f.workspaces.refresh()
        f.settle()
        f.refuse("a", WorkspaceRefusal.NotAdmitted, before)
        assertEquals("a", f.activeId, "refused before the refresh that gave it another chance")
        val stay = f.wire.visit
        f.workspaces.select("b")
        f.workspaces.select("a")
        f.refuse("a", WorkspaceRefusal.NotAdmitted, stay)
        assertEquals("a", f.activeId, "refused during an earlier stay")
        val last = f.wire.visit
        f.signOut()
        f.signIn("you", generation = 2)
        assertEquals("a", f.activeId)
        f.refuse("a", WorkspaceRefusal.NotAdmitted, last)
        assertEquals("a", f.activeId, "refused to the account before")
        f.refuse("a", WorkspaceRefusal.NotAdmitted)
        assertEquals("b", f.activeId)
    }

    @Test
    fun aRefusalAboutAWorkspaceTheRequestNamedElsewhereSaysNothingOfTheActiveOne() = runTest {
        val f = Fixture(this)
        f.signIn()
        f.refuse("b", WorkspaceRefusal.NotAdmitted)
        assertEquals("a", f.activeId, "the request carried b")
        f.refuse("a", WorkspaceRefusal.NotAdmitted, address = "https://api.test/workspaces/api/v1/b/members")
        assertEquals("a", f.activeId, "the request was about b")
        f.refuse("a", WorkspaceRefusal.NotAdmitted, address = "https://api.test/tasks/api/v1/tasks")
        assertEquals("b", f.activeId)
    }

    // ---------------------------------------------------------------- one account after another

    @Test
    fun anotherAccountWithoutASignOutIsNeverNamedTheLastOnesWorkspace() = runTest {
        val stores = KeptStores()
        val f = Fixture(this, Fixture.memoryCache(this, stores))
        f.signIn()
        f.otherBrick()
        val gate = CompletableDeferred<Unit>()
        stores.onDestroy = { gate.await() }
        val move = async { f.workspaces.select("b") }
        f.settle()
        assertEquals("b", f.wire.current())
        // The other account's session is there while the first one's move is still under way.
        f.preferred = "c"
        f.session.value = SessionState.Authenticated(2, "you")
        f.settle()
        assertNull(f.wire.current(), "the next account's requests name the last one's workspace")
        gate.complete(Unit)
        move.await()
        f.settle()
        assertEquals("c" to "c", f.activeId to f.wire.current())
    }

    @Test
    fun aMoveUnderWayAtASignOutDoesNotNameItsWorkspaceAgain() = runTest {
        val stores = KeptStores()
        val f = Fixture(this, Fixture.memoryCache(this, stores))
        f.signIn()
        f.otherBrick()
        val named = mutableListOf<String?>()
        // The session ends at the very moment the old workspace is being closed.
        f.workspaces.onLeave { f.wire.end() }
        stores.onDestroy = { named += f.wire.current() }
        f.workspaces.select("b")
        assertEquals(listOf<String?>(null), named)
    }

    @Test
    fun oneAccountsListIsNeverStoredAsAnothers() = runTest {
        val f = Fixture(this)
        f.signIn("me")
        val gate = f.hold(Ops.LIST)
        val link = async { f.workspaces.openFromLink("x") }
        f.settle()
        f.letThrough(Ops.LIST)
        f.rows = listOf(row("mine"))
        f.signIn("you", generation = 2)
        gate.complete(Unit)
        assertEquals(LinkOutcome.Superseded, link.await())
        f.settle()
        assertEquals("mine", f.activeId)
        assertNull(f.cache.peek(listSpec("me")), "the first account's list lies in the second one's data")
    }

    // ---------------------------------------------------------------- a restart

    @Test
    fun aRestartInTheMiddleOfAMoveEndsInOneWorkspaceWithOnlyItsData() = runTest {
        val stores = KeptStores()
        val f = Fixture(this, Fixture.memoryCache(this, stores))
        f.preferred = "a"
        f.signIn()
        f.otherBrick()
        // The process dies while the old workspace's data is being deleted.
        stores.onDestroy = { awaitCancellation() }
        val move = async { f.workspaces.select("b") }
        f.settle()
        assertEquals(listOf("a"), stores.workspaces())
        move.cancel()
        stores.onDestroy = {}
        val again = Fixture(this, Fixture.memoryCache(this, stores))
        again.preferred = f.preferred
        again.signIn()
        val shown = again.otherBrick()
        assertEquals("b" to "b", again.activeId to again.wire.current())
        assertEquals("tasks-of-b", shown.last())
        assertEquals(listOf("b"), stores.workspaces(), "the data of the workspace left outlived the restart")
    }

    @Test
    fun aWorkspaceIsMadeAndChosenAsTheAccountThatAsked() = runTest {
        val f = Fixture(this)
        f.canCreate = true
        f.signIn("one")
        val created = f.hold(Ops.CREATE)
        val making = async { f.workspaces.create("New") }
        f.settle()
        // The space exists; the choice of it is still to be sent when another account takes over.
        f.signOut("one", SessionEnd.AccountChanged)
        f.signIn("two", generation = 2)
        created.complete(Unit)
        making.await()
        assertEquals(listOf<String?>("one"), f.sentAs.filter { it.first == Ops.PREFER }.map { it.second }, "the choice was made for another account")
    }
}
