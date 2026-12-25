@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.cache

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.wire.KeyPattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** What an account has not sent yet waits for that account when another one takes over, and for nobody else. */
class HeldEntriesTest {
    private val clock = TestClock()
    private val unsent = spec("chat", "outbox", local = true)
    private val rooms = spec("chat", "rooms")

    private fun TestScope.cache(factory: CacheStoreFactory) = newCache(backgroundScope, clock, factory)

    /** Both kinds of storage: one that keeps a closed partition and the default one that forgets it. */
    private fun each(test: suspend TestScope.(CacheStoreFactory) -> Unit) {
        for (factory in listOf(DurableMemoryFactory(), MemoryCacheStoreFactory())) runTest { test(factory) }
    }

    private suspend fun ManagedStapelCache.taken(from: String, by: String?) {
        wipe(WipeTarget.Account(from, keepLocal = true))
        setAccount(by)
    }

    @Test
    fun theUnsentEntriesAreBackWithTheirAccountAndTheRestIsGone() = each { factory ->
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        cache.write(rooms, "rooms of a")
        cache.taken("a", by = "b")
        assertNull(cache.peek(unsent), "b reads a's outbox")
        cache.write(unsent, "from b")
        cache.taken("b", by = "a")
        assertEquals("from a", cache.peek(unsent)?.data)
        assertNull(cache.peek(rooms))
        assertFalse(PartitionId.held("a") in factory.listPartitions(), "the held copy is gone once it is back")
    }

    @Test
    fun aRestartUnderTheOtherAccountKeepsThem() = runTest {
        val factory = DurableMemoryFactory()
        val before = cache(factory)
        before.setAccount("a")
        before.write(unsent, "from a")
        before.taken("a", by = "b")
        before.close()
        val after = cache(factory)
        after.setAccount("b")
        after.wipe(WipeTarget.AllAccountsExcept("b"))
        after.wipe(WipeTarget.AllAccounts)
        after.setAccount("a")
        assertEquals("from a", after.peek(unsent)?.data)
    }

    @Test
    fun anEntryNotReadInThisProcessIsKeptToo() = runTest {
        val factory = DurableMemoryFactory()
        cache(factory).apply { setAccount("a") }.apply { write(unsent, "from a") }.close()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.taken("a", by = "b")
        cache.setAccount("a")
        assertEquals("from a", cache.peek(unsent)?.data)
    }

    @Test
    fun whatAnotherProcessDeletedMeanwhileIsKeptFromMemory() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        factory.open(PartitionId.account("a")).entries.clear()
        cache.taken("a", by = "b")
        cache.setAccount("a")
        assertEquals("from a", cache.peek(unsent)?.data)
    }

    @Test
    fun aSignOutDeletesThemHeldOrNot() = each { factory ->
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        cache.taken("a", by = "b")
        cache.wipe(WipeTarget.Account("a"))
        cache.setAccount("a")
        assertNull(cache.peek(unsent))
        cache.write(unsent, "again")
        cache.wipe(WipeTarget.Account("a"))
        cache.setAccount("a")
        assertNull(cache.peek(unsent))
    }

    @Test
    fun aHandleTakenBeforeTheSwitchWritesNowhere() = each { factory ->
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        val local = cache.bind(unsent)
        val answer = cache.bind(rooms)
        assertEquals("a", local.accountId)
        cache.taken("a", by = "b")
        assertFalse(local.write("late"))
        assertFalse(answer.write("late"))
        assertNull(cache.peek(unsent))
        assertNull(cache.peek(rooms))
        assertEquals("b", cache.bind(unsent).accountId)
        cache.setAccount("a")
        assertEquals("from a", cache.peek(unsent)?.data, "a late write changed what is held")
        assertNull(cache.peek(rooms))
    }

    @Test
    fun aStoreThatRefusesTheCopyStillLosesTheAccountsData() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        factory.onOpen = { if (it.isHeld) error("disk full") }
        cache.taken("a", by = "b")
        assertNull(cache.peek(unsent))
        assertFalse(PartitionId.account("a") in factory.listPartitions())
    }

    /** Opening anything finishes the deletions owed; the workspace of the signed-out state opens during the wipe. */
    @Test
    fun aWorkspaceThatOpensDuringTheWipeDoesNotDeleteThemFirst() = runTest {
        val factory = DurableMemoryFactory()
        // Written by an earlier process, so that only the store has it.
        cache(factory).apply { setAccount("a") }.apply { write(unsent, "from a") }.close()
        val cache = newCache(backgroundScope, clock, factory, workspaces = WorkspacePartitions(emptySet()))
        cache.setAccount("a")
        cache.setWorkspace(null, WorkspaceScope.Of("w"))
        cache.taken("a", by = "b")
        cache.setAccount("a")
        assertEquals("from a", cache.peek(unsent)?.data)
    }

    /** A write that never ends holds the partition's lock: the copy and the sign-out do without it. */
    @Test
    fun aStuckWriteCostsNeitherTheUnsentEntriesNorTheBudget() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        val stuck = CompletableDeferred<Unit>()
        factory.onPut = { if (it.payload.decodeToString() == "\"late\"") stuck.await() }
        // The store waits as long for the running call before it gives up on closing.
        factory.onDestroy = { if (it == PartitionId.account("a")) delay(2.seconds) }
        val entry = cache.bind(unsent)
        val late = async { entry.write("late") }
        runCurrent()
        val taken = backgroundScope.launch { cache.taken("a", by = "b") }
        advanceTimeBy(3.seconds)
        val ended = taken.isCompleted
        val read = if (ended) cache.peek(unsent) else null
        stuck.complete(Unit)
        assertTrue(ended, "outlasts the session's budget for its hooks")
        assertNull(read)
        assertFalse(late.await(), "a write that is in no copy says so")
        cache.taken("b", by = "a")
        assertEquals("from a", cache.peek(unsent)?.data)
    }

    @Test
    fun aWriteThatIsAlmostDoneIsKept() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        factory.onPut = { if (it.payload.decodeToString() == "\"newer\"") delay(100.milliseconds) }
        val entry = cache.bind(unsent)
        val write = async { entry.write("newer") }
        runCurrent()
        cache.taken("a", by = "b")
        assertTrue(write.await())
        cache.taken("b", by = "a")
        assertEquals("newer", cache.peek(unsent)?.data)
    }

    @Test
    fun aCopyThatDoesNotEndIsGivenUp() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        val stuck = CompletableDeferred<Unit>()
        factory.onOpen = { if (it.isHeld) stuck.await() }
        val wipe = backgroundScope.launch { cache.wipe(WipeTarget.Account("a", keepLocal = true)) }
        advanceTimeBy(10.seconds)
        val ended = wipe.isCompleted
        // Released before anything is asserted: a wipe cannot be cancelled, and the test would wait for it.
        stuck.complete(Unit)
        assertTrue(ended, "the wipe waits for the copy for ever")
        assertFalse(PartitionId.account("a") in factory.listPartitions())
    }

    @Test
    fun whatAnotherProcessLeftOpenIsKeptToo() = runTest {
        val factory = DurableMemoryFactory()
        cache(factory).apply { setAccount("a") }.apply { write(unsent, "from a") }.close()
        val cache = cache(factory)
        cache.setAccount("b")
        cache.wipe(WipeTarget.Account("a", keepLocal = true))
        assertFalse(PartitionId.account("a") in factory.listPartitions())
        cache.setAccount("a")
        assertEquals("from a", cache.peek(unsent)?.data)
    }

    /** A sign-out gave the entries up; its deletion is only not done yet. */
    @Test
    fun whatASignOutStillHasToDeleteIsNotKept() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        factory.onDestroy = { error("the file is busy") }
        assertFails { cache.wipe(WipeTarget.Account("a")) }
        assertFails { cache.wipe(WipeTarget.Account("a", keepLocal = true)) }
        factory.onDestroy = {}
        cache.setAccount("a")
        assertNull(cache.peek(unsent), "signed out, and back all the same")
    }

    @Test
    fun aHeldCopyThatOutlivesItsReturnDoesNotComeBack() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        factory.onDestroy = { if (it.isHeld) error("the file is busy") }
        cache.taken("a", by = "a")
        assertEquals("from a", cache.peek(unsent)?.data)
        cache.remove(KeyPattern.exact(unsent.key))
        factory.onDestroy = {}
        cache.taken("a", by = "b")
        cache.setAccount("a")
        assertNull(cache.peek(unsent), "sent already, and queued again")
    }

    @Test
    fun anAccountWithoutAStoreIsStillNamedAndKept() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        factory.onOpen = { if (it == PartitionId.account("a")) error("disk full") }
        assertFails { cache.setAccount("a") }
        cache.setAccountUnstored("a")
        val entry = cache.bind(unsent)
        assertEquals("a", entry.accountId)
        assertTrue(entry.write("from a"))
        cache.taken("a", by = "b")
        assertNull(cache.peek(unsent))
        factory.onOpen = {}
        cache.setAccount("a")
        assertEquals("from a", cache.peek(unsent)?.data)
    }

    @Test
    fun aHeldPartitionIsNamedAndParsed() {
        val held = PartitionId.held("a")
        assertEquals(held, PartitionId.parse(held.name))
        assertTrue(held.isHeld && held.isAccount && !held.isWorkspace)
        assertFalse(PartitionId.account("a").isHeld)
    }
}
