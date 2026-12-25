@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.cache

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.wire.CacheScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** User-scoped data of an app with workspaces: one partition per workspace, account-wide namespaces apart. */
class WorkspacePartitionsTest {
    private val clock = TestClock()
    private val factory = DurableMemoryFactory()
    private val rooms = spec("chat", "rooms")
    private val mine = spec("workspaces", "list")

    private fun TestScope.cache(factory: CacheStoreFactory = this@WorkspacePartitionsTest.factory) =
        newCache(backgroundScope, clock, factory, workspaces = WorkspacePartitions(setOf("workspaces")))

    /** Collects [spec] answered by [answer] and returns what was shown. */
    private fun TestScope.watch(cache: StapelCache, spec: QuerySpec<String>, answer: suspend () -> String): List<String> {
        val shown = mutableListOf<String>()
        backgroundScope.launch { cache.observe(spec) { StapelResult.Ok(answer()) as StapelResult<String, TransportFailure> }.collect { shown += it.short() } }
        runCurrent()
        return shown
    }

    @Test
    fun aSwitchMovesObserversToTheNewWorkspaceAndNeverShowsTheOldOnesData() = runTest {
        val cache = cache()
        var active = "a"
        cache.setAccount("me")
        val shown = watch(cache, rooms) { "rooms-of-$active" }
        val account = watch(cache, mine) { "both" }
        assertEquals(listOf("L"), shown, "read before the workspace was known")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        runCurrent()
        active = "b"
        cache.setWorkspace("me", WorkspaceScope.Of("b"))
        runCurrent()
        assertEquals(listOf("L", "R:rooms-of-a", "L", "R:rooms-of-b"), shown)
        assertEquals(listOf("L", "R:both"), account, "account-wide data does not follow the workspace")
        assertEquals("rooms-of-b", cache.peek(rooms)?.data)
    }

    @Test
    fun anAnswerForTheWorkspaceLeftIsDropped() = runTest {
        val cache = cache()
        val gate = CompletableDeferred<Unit>()
        var active = "a"
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        val shown = watch(cache, rooms) {
            val asked = active
            if (asked == "a") gate.await()
            "rooms-of-$asked"
        }
        active = "b"
        cache.setWorkspace("me", WorkspaceScope.Of("b"))
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("L", "R:rooms-of-b"), shown)
    }

    @Test
    fun theOrderOfAccountAndWorkspaceDoesNotMatterAndAnotherAccountWaits() = runTest {
        val cache = cache()
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        val shown = watch(cache, rooms) { "x" }
        assertEquals(listOf("L"), shown)
        cache.setAccount("me")
        runCurrent()
        assertEquals(listOf("L", "R:x"), shown)
        cache.setAccount("other")
        runCurrent()
        assertEquals("L", shown.last(), "another account's data was read under a workspace nobody chose for it")
    }

    @Test
    fun pendingWaitsNoneIsReadAndNotKeptAndSignedOutReadsAsBefore() = runTest {
        val cache = cache()
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Pending)
        val shown = watch(cache, rooms) { "x" }
        assertEquals(listOf("L"), shown)
        cache.setWorkspace("me", WorkspaceScope.None)
        runCurrent()
        assertEquals("R:x", shown.last())
        assertNull(cache.peek(rooms))
        assertTrue(factory.listPartitions().isEmpty(), "${factory.listPartitions()}")
        cache.wipe(WipeTarget.Account("me"))
        cache.setAccount(null)
        assertEquals("y", watch(cache, spec("site", "public")) { "y" }.last().removePrefix("R:"), "signed out, a public read hangs")
    }

    @Test
    fun droppingAWorkspaceKeepsTheAccountsDataAndTheOneKept() = runTest {
        val cache = cache()
        val hooked = mutableListOf<WipeTarget>()
        cache.addWipeHook { hooked += it }
        runCurrent()
        cache.setAccount("me")
        cache.write(mine, "both")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        cache.write(rooms, "rooms-of-a")
        cache.setWorkspace("me", WorkspaceScope.Of("b"))
        cache.write(rooms, "rooms-of-b")
        assertEquals(1, cache.wipe(WipeTarget.Workspaces("me", except = "b")).partitions)
        assertEquals(0, cache.wipe(WipeTarget.Workspaces("me", except = "b")).partitions)
        assertEquals(1, hooked.size, "a wipe that dropped nothing ran the hooks")
        assertEquals("rooms-of-b", cache.peek(rooms)?.data)
        assertEquals("both", cache.peek(mine)?.data)
        assertEquals(setOf(PartitionId.account("me"), PartitionId.workspace("me", "b")), factory.listPartitions().toSet())
    }

    @Test
    fun wipingTheOpenWorkspaceLeavesItsReadsWaiting() = runTest {
        val cache = cache()
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        val shown = watch(cache, rooms) { "x" }
        cache.wipe(WipeTarget.Workspaces("me"))
        runCurrent()
        assertEquals("L", shown.last())
    }

    @Test
    fun theEndOfASessionTakesEveryWorkspaceOfTheAccount() = runTest {
        val cache = cache()
        cache.setAccount("other")
        cache.setWorkspace("other", WorkspaceScope.Of("a"))
        cache.write(rooms, "foreign")
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        cache.write(rooms, "rooms-of-a")
        assertEquals(2, factory.listPartitions().size)
        cache.wipe(WipeTarget.AllAccountsExcept("me"))
        assertEquals(listOf(PartitionId.workspace("me", "a")), factory.listPartitions())
        assertEquals("rooms-of-a", cache.peek(rooms)?.data)
        cache.wipe(WipeTarget.Account("me"))
        assertTrue(factory.listPartitions().isEmpty(), "${factory.listPartitions()}")
    }

    @Test
    fun aCacheBuiltWithoutWorkspacesRefusesOne() = runTest {
        val cache = newCache(backgroundScope, clock, factory)
        assertFailsWith<IllegalStateException> { cache.setWorkspace("me", WorkspaceScope.None) }
        cache.setAccount("me")
        assertEquals("R:x", watch(cache, rooms) { "x" }.last())
    }

    @Test
    fun aLocalEntryStaysWithTheAccountThroughEveryMoveAndARestart() = runTest {
        val outbox = spec("chat", "outbox", local = true)
        val cache = cache()
        val waiting = async { cache.write(outbox, "queued") }
        runCurrent()
        assertFalse(waiting.isCompleted, "a write made before the account is known was dropped")
        cache.setAccount("me")
        waiting.await()
        assertEquals("queued", cache.peek(outbox)?.data, "it waits for a workspace")
        for (id in listOf("a", "b", "a")) {
            cache.setWorkspace("me", WorkspaceScope.Of(id))
            cache.wipe(WipeTarget.Workspaces("me", except = id))
            assertEquals("queued", cache.peek(outbox)?.data, "lost in $id")
        }
        val again = cache()
        again.setAccount("me")
        again.setWorkspace("me", WorkspaceScope.Of("b"))
        assertEquals("queued", again.peek(outbox)?.data, "lost in a restart")
        again.wipe(WipeTarget.Account("me"))
        again.setAccount("me")
        assertNull(again.peek(outbox), "it outlived the session")
    }

    @Test
    fun anUpdateThatFinishesAfterAMoveDoesNotLandInTheNewWorkspace() = runTest {
        val cache = cache()
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        cache.write(rooms, "rooms-of-a")
        // Read from the store again, held there while the person moves.
        cache.setWorkspace("me", WorkspaceScope.None)
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        val gate = CompletableDeferred<Unit>()
        factory.onGet = { gate.await() }
        val update = async { cache.update(rooms) { "$it+" } }
        runCurrent()
        cache.setWorkspace("me", WorkspaceScope.Of("b"))
        factory.onGet = {}
        gate.complete(Unit)
        assertFalse(update.await())
        assertNull(cache.peek(rooms), "one workspace's rows are shown as another's")
    }

    @Test
    fun aBoundEntryWritesWhereItWasTakenOrNowhere() = runTest {
        val cache = cache()
        cache.setAccount("me")
        assertFalse(cache.bind(rooms).write("too early"), "there was no workspace to write in")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        val inA = cache.bind(rooms)
        assertTrue(inA.write("rooms-of-a") && inA.update { "$it+" } && inA.isOpen)
        assertEquals("rooms-of-a+", inA.peek()?.data)
        cache.setWorkspace("me", WorkspaceScope.Of("b"))
        assertFalse(inA.write("late") || inA.update { "$it+" } || inA.isOpen)
        assertNull(inA.peek())
        assertNull(cache.peek(rooms), "a late write landed in the workspace open by then")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        assertEquals("rooms-of-a+", cache.peek(rooms)?.data)
    }

    @Test
    fun aStoreThatDoesNotOpenLeavesReadsWaitingAndNeverInTheOldWorkspace() = runTest {
        val cache = cache()
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        val shown = watch(cache, rooms) { "x" }
        factory.onOpen = { error("no space left") }
        assertFailsWith<IllegalStateException> { cache.setWorkspace("me", WorkspaceScope.Of("b")) }
        runCurrent()
        assertEquals("L", shown.last())
        factory.onOpen = {}
        cache.setWorkspace("me", WorkspaceScope.Of("b"))
        runCurrent()
        assertEquals("R:x", shown.last())
    }

    @Test
    fun aWipeThatFailsHasClosedTheDataFirstAndItsHooksRunNextTime() = runTest {
        val cache = cache()
        var broken = true
        val hooked = mutableListOf<WipeTarget>()
        cache.addWipeHook { if (broken) error("a broken hook") else hooked += it }
        runCurrent()
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        cache.write(rooms, "rooms-of-a")
        cache.setWorkspace("me", WorkspaceScope.Of("b"))
        assertFailsWith<IllegalStateException> { cache.wipe(WipeTarget.Workspaces("me", except = "b")) }
        broken = false
        cache.wipe(WipeTarget.Workspaces("me", except = "b"))
        assertEquals(1, hooked.size, "what the hook clears stayed for good")
        factory.onList = { error("the directory cannot be read") }
        cache.write(rooms, "rooms-of-b")
        assertFailsWith<IllegalStateException> { cache.wipe(WipeTarget.Account("me")) }
        assertNull(cache.peek(rooms), "the data of a session that ended is still readable")
    }

    @Test
    fun whatAWipeCouldNotDeleteIsDeletedBeforeAnythingOpensAndNeverOpensItself() = runTest {
        val observer = RecordingObserver()
        val cache = newCache(backgroundScope, clock, factory, observer, workspaces = WorkspacePartitions(setOf("workspaces")))
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        cache.write(rooms, "rooms-of-a")
        cache.write(mine, "both")
        val own = PartitionId.account("me")
        factory.onDestroy = { if (it == own) error("the file is busy") }
        assertFailsWith<IllegalStateException> { cache.wipe(WipeTarget.Account("me")) }
        assertEquals(listOf(own), factory.listPartitions(), "one partition that fails kept the others")
        assertFailsWith<IllegalStateException> { cache.setAccount("me") }
        assertNull(cache.peek(mine), "the data of a session that ended is readable")

        cache.setAccount("other")
        assertTrue(observer.events.any { it is CacheEvent.StorageFailed }, "it stays on disk and nobody is told")
        cache.wipe(WipeTarget.Account("other"))
        factory.onDestroy = {}
        var left: List<PartitionId>? = null
        factory.onOpen = { left = factory.listPartitions() }
        cache.setAccount("other")
        assertEquals(emptyList(), left, "another account opened first")
        cache.setAccount("me")
        assertNull(cache.peek(mine))
    }

    @Test
    fun aWipeThatCouldNotListThePartitionsIsFinishedBeforeTheyOpen() = runTest {
        val cache = cache()
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        cache.write(rooms, "rooms-of-a")
        cache.setWorkspace("me", WorkspaceScope.Of("b"))
        factory.onList = { error("the directory cannot be read") }
        assertFailsWith<IllegalStateException> { cache.wipe(WipeTarget.Account("me")) }
        assertFailsWith<IllegalStateException> { cache.setAccount("me") }
        factory.onList = {}
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        assertNull(cache.peek(rooms), "a workspace nobody could list outlived the session")
    }

    @Test
    fun aReadThatRunsWhileTheAccountClosesAnswersNothing() = runTest {
        val cache = cache()
        cache.setAccount("me")
        cache.write(mine, "both")
        cache.setAccount("other")
        cache.setAccount("me")
        val gate = CompletableDeferred<Unit>()
        factory.onGet = { gate.await() }
        val read = async { cache.peek(mine) }
        runCurrent()
        cache.setAccount("other")
        gate.complete(Unit)
        assertNull(read.await(), "one account's data was read in another's session")
    }

    @Test
    fun theHooksOfAWipeRunAlsoWhenItCannotDelete() = runTest {
        val cache = cache()
        val hooked = mutableListOf<WipeTarget>()
        cache.addWipeHook { hooked += it }
        runCurrent()
        cache.setAccount("me")
        cache.write(mine, "both")
        factory.onDestroy = { error("the file is busy") }
        assertFailsWith<IllegalStateException> { cache.wipe(WipeTarget.Account("me")) }
        assertEquals(listOf<WipeTarget>(WipeTarget.Account("me")), hooked, "what the hooks clear outlived the session")
    }

    @Test
    fun aDeletionThatFailedIsTriedAgainWhileSignedOut() = runTest {
        val cache = cache()
        cache.setAccount("me")
        cache.write(mine, "both")
        factory.onDestroy = { error("the file is busy") }
        assertFailsWith<IllegalStateException> { cache.wipe(WipeTarget.Account("me")) }
        cache.setAccount(null)
        assertEquals(1, factory.listPartitions().size, "inversion guard: it still cannot be deleted")
        factory.onDestroy = {}
        cache.setAccount(null)
        assertEquals(emptyList(), factory.listPartitions(), "nothing tries again while signed out")
    }

    @Test
    fun anAppPartitionThatDoesNotOpenIsServedFromMemory() = runTest {
        val observer = RecordingObserver()
        val cache = newCache(backgroundScope, clock, factory, observer)
        val public = spec("site", "public", scope = CacheScope.App)
        cache.write(public, "old")
        factory.onDestroy = { error("the file is busy") }
        assertFailsWith<IllegalStateException> { cache.wipe(WipeTarget.Everything) }
        assertNull(cache.peek(public), "wiped data is readable")
        assertEquals("R:new", watch(cache, public) { "new" }.last())
        assertEquals("new", cache.peek(public)?.data)
        assertTrue(observer.events.any { it is CacheEvent.StorageFailed && it.operation == "opening app" })
    }

    @Test
    fun aCacheThatClosesShowsNothingWhileItsStoresClose() = runTest {
        val cache = cache()
        cache.setAccount("me")
        val shown = watch(cache, mine) { "both" }
        assertEquals("R:both", shown.last())
        val gate = CompletableDeferred<Unit>()
        factory.onClose = { gate.await() }
        val closing = async { cache.close() }
        runCurrent()
        assertEquals("L", shown.last(), "a closing partition is still on screen")
        gate.complete(Unit)
        closing.await()
    }

    /** The wipe itself opens the workspace that did not open before: what it deletes is still its own to report. */
    @Test
    fun aWipeThatOpensTheWorkspaceKeptReportsWhatItDeleted() = runTest {
        val cache = cache()
        val hooked = mutableListOf<WipeTarget>()
        cache.addWipeHook { hooked += it }
        cache.setAccount("me")
        cache.setWorkspace("me", WorkspaceScope.Of("a"))
        cache.write(rooms, "rooms-of-a")
        factory.onOpen = { error("no space left") }
        assertFailsWith<IllegalStateException> { cache.setWorkspace("me", WorkspaceScope.Of("b")) }
        factory.onOpen = {}
        val target = WipeTarget.Workspaces("me", except = "b")
        assertEquals(1, cache.wipe(target).partitions)
        assertEquals(listOf<WipeTarget>(target), hooked)
        assertFalse(PartitionId.workspace("me", "a") in factory.listPartitions())
    }
}
