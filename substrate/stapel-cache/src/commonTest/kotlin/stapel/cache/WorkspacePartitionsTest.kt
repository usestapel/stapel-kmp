@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.cache

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.result.StapelResult
import stapel.result.TransportFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
}
