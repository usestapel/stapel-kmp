@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.cache

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.state.Resource
import stapel.wire.KeyPattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertIs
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
    private fun each(test: suspend TestScope.(CacheStoreFactory) -> Unit) = runTest {
        for (factory in listOf(DurableMemoryFactory(), MemoryCacheStoreFactory())) test(factory)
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

    /** Nothing stored and nothing readable are two answers: only the first means that nothing is unsent. */
    @Test
    fun aStoreThatCannotBeReadIsNotAnEmptyOne() = runTest {
        for (broken in listOf(false, true)) {
            val factory = DurableMemoryFactory()
            val cache = cache(factory)
            cache.setAccount("a")
            if (broken) factory.onGet = { error("the disk") }
            val seen = cache.observe(unsent) { StapelResult.Err(TransportFailure.Offline("none")) }.first { it !is Resource.Loading }
            val error = assertIs<Resource.Failed>(seen).error
            if (broken) assertIs<TransportFailure.Unexpected>(error) else assertEquals<Any>(TransportFailure.Offline("none"), error)
        }
    }

    /** Between [ManagedStapelCache.expectAccount] and the next account nothing is anybody's; nothing is deleted either. */
    @Test
    fun whileAnAccountIsExpectedWritesAndReadsWaitForIt() = runTest {
        val cache = cache(DurableMemoryFactory())
        cache.setAccount("a")
        cache.write(rooms, "rooms of a")
        cache.expectAccount()
        assertNull(cache.peek(rooms), "a's partition still answers")
        val writing = backgroundScope.launch { cache.write(unsent, "of the next") }
        runCurrent()
        assertFalse(writing.isCompleted, "written nowhere, or as a's")
        cache.setAccount("b")
        runCurrent()
        assertTrue(writing.isCompleted)
        assertEquals("of the next", cache.peek(unsent)?.data)
        assertNull(cache.peek(rooms))
        cache.expectAccount()
        cache.setAccount("a")
        assertEquals("rooms of a", cache.peek(rooms)?.data)
        assertNull(cache.peek(unsent))
    }

    /** Files that a held entry names are deleted on false alone: whatever is not known counts as held. */
    @Test
    fun whetherOthersEntriesAreHeldIsSaidOnlyWhenItIsKnown() = each { factory ->
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        assertEquals(false, cache.holdsOthers(), "its own entries are not another's")
        cache.taken("a", by = "b")
        assertEquals(true, cache.holdsOthers())
        cache.taken("b", by = null)
        assertEquals(true, cache.holdsOthers(), "nobody is signed in")
        cache.wipe(WipeTarget.Account("a"))
        cache.setAccount("a")
        assertEquals(false, cache.holdsOthers(), "given up")
        cache.setAccountUnstored("c")
        assertNull(cache.holdsOthers(), "an account without a stored cache")
        cache.setAccount("a")
        if (factory is DurableMemoryFactory) {
            factory.onList = { error("the disk") }
            assertNull(cache.holdsOthers(), "the storage does not answer")
        }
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

    /** A storage may answer with a cancellation of its own; it is one more way to fail, not the end of the wipe. */
    @Test
    fun aCancellationMadeUpByTheStorageStopsNeitherTheDeletionNorTheHooks() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        var hooks = 0
        cache.addWipeHook { hooks++ }
        cache.setAccount("a")
        cache.write(unsent, "from a")
        factory.onOpen = { if (it.isHeld) throw CancellationException("the transaction was aborted") }
        val wiped = runCatching { cache.wipe(WipeTarget.Account("a", keepLocal = true)) }
        assertFalse(PartitionId.account("a") in factory.listPartitions(), "a's data is still stored")
        assertEquals(1, hooks, "the hooks did not run")
        assertTrue(wiped.isSuccess)
    }

    /** Whatever ends the copy, the partition is on the list of what to delete before anything opens. */
    @Test
    fun aCopyThatThrowsLeavesThePartitionOwed() = runTest {
        val factory = DurableMemoryFactory()
        val cache = newCache(
            backgroundScope, clock, factory,
            observer = { if (it is CacheEvent.StorageFailed && "keeping" in it.operation) error("the app's observer") },
        )
        cache.setAccount("a")
        cache.write(rooms, "rooms of a")
        cache.write(unsent, "from a")
        factory.onOpen = { if (it.isHeld) error("disk full") }
        assertFails { cache.wipe(WipeTarget.Account("a", keepLocal = true)) }
        factory.onOpen = {}
        cache.setAccount("a")
        assertNull(cache.peek(rooms), "the data of the session that ended is back")
    }

    /** The same of accounts whose partitions are only stored: none of them is open, so only the list names them. */
    @Test
    fun aCopyThatThrowsLeavesTheStoredPartitionsOwedToo() = runTest {
        val factory = DurableMemoryFactory()
        cache(factory).apply { setAccount("a") }.apply { write(rooms, "rooms of a") }.apply { write(unsent, "from a") }.close()
        val cache = newCache(
            backgroundScope, clock, factory,
            observer = { if (it is CacheEvent.StorageFailed && "keeping" in it.operation) error("the app's observer") },
        )
        cache.setAccount("b")
        factory.onOpen = { if (it.isHeld) error("disk full") }
        assertFails { cache.wipe(WipeTarget.AllAccountsExcept("b", keepLocal = true)) }
        factory.onOpen = {}
        cache.setAccount("a")
        assertNull(cache.peek(rooms), "the data of the session that ended is back")
    }

    /** Two tabs of one browser: one storage, two memories, and both leave the account. */
    private suspend fun TestScope.twoTabs(factory: DurableMemoryFactory, first: String, second: String): Pair<ManagedStapelCache, ManagedStapelCache> {
        val one = cache(factory).apply { setAccount("a") }
        one.write(unsent, first)
        clock.advance(1.seconds)
        val two = cache(factory).apply { setAccount("a") }
        two.write(unsent, second)
        clock.advance(1.seconds)
        return one to two
    }

    @Test
    fun ofTwoTabsTheNewestEntryIsKeptWhicheverLeavesFirst() = runTest {
        // The second tab queued m2, then the second tab sent m1: neither is lost, neither is sent again.
        for ((before, newest) in listOf("m1" to "m1,m2", "m1" to "")) {
            for (olderFirst in listOf(true, false)) {
                val factory = DurableMemoryFactory()
                val (older, newer) = twoTabs(factory, before, newest)
                for (tab in if (olderFirst) listOf(older, newer) else listOf(newer, older)) tab.taken("a", by = "b")
                older.setAccount("a")
                assertEquals(newest, older.peek(unsent)?.data, "older first: $olderFirst")
            }
        }
    }

    /** One tab left the account and set its copy aside; the other goes on as the account and stores something newer. */
    @Test
    fun whatIsGivenBackDoesNotReplaceWhatIsNewer() = runTest {
        for (heldIsNewer in listOf(true, false)) {
            val factory = DurableMemoryFactory()
            val held = StoredEntry(unsent.key.storageKey, "chat", "\"held\"".encodeToByteArray(), "h1", clock.millis + if (heldIsNewer) 3 else 1, false)
            val own = StoredEntry(unsent.key.storageKey, "chat", "\"own\"".encodeToByteArray(), "h1", clock.millis + 2, false)
            factory.open(PartitionId.held("a")).entries.put(held)
            factory.open(PartitionId.account("a")).entries.put(own)
            val cache = cache(factory)
            cache.setAccount("a")
            assertEquals(if (heldIsNewer) "held" else "own", cache.peek(unsent)?.data)
        }
    }

    /** The index of local entries is one row that both tabs write. */
    @Test
    fun aLocalEntryOfAnotherTabIsKeptToo() = runTest {
        val factory = DurableMemoryFactory()
        val drafts = spec("chat", "drafts", local = true)
        val one = cache(factory).apply { setAccount("a") }
        assertNull(one.peek(unsent))
        one.write(unsent, "from one")
        val two = cache(factory).apply { setAccount("a") }
        two.write(drafts, "from two")
        one.write(spec("chat", "third", local = true), "x")
        one.taken("a", by = "b")
        one.setAccount("a")
        assertEquals("from two", one.peek(drafts)?.data)
    }

    /** The app was closed as a, and the browser's session is b's when it starts again. */
    @Test
    fun aColdStartAsAnotherAccountKeepsThemWhenAsked() = runTest {
        for (keep in listOf(true, false)) {
            val factory = DurableMemoryFactory()
            cache(factory).apply { setAccount("a") }.apply { write(unsent, "from a") }.apply { write(rooms, "rooms of a") }.close()
            val cache = cache(factory)
            cache.setAccount("b")
            cache.wipe(WipeTarget.AllAccountsExcept("b", keepLocal = keep))
            assertFalse(PartitionId.account("a") in factory.listPartitions())
            assertNull(cache.peek(unsent), "b reads a's outbox")
            cache.setAccount("a")
            assertEquals(if (keep) "from a" else null, cache.peek(unsent)?.data)
            assertNull(cache.peek(rooms))
        }
    }

    @Test
    fun aColdStartDoesNotKeepWhatASignOutStillHasToDelete() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        factory.onDestroy = { if (it == PartitionId.account("a")) error("the file is busy") }
        assertFails { cache.wipe(WipeTarget.Account("a")) }
        cache.setAccount("b")
        runCatching { cache.wipe(WipeTarget.AllAccountsExcept("b", keepLocal = true)) }
        factory.onDestroy = {}
        cache.setAccount("a")
        assertNull(cache.peek(unsent), "signed out, and back all the same")
    }

    /** A sign-out deleted what was held, and the storage has not done it yet. */
    @Test
    fun aHeldCopyThatIsOwedIsNotGivenBack() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "from a")
        cache.taken("a", by = "b")
        factory.onDestroy = { if (it.isHeld) error("the file is busy") }
        assertFails { cache.wipe(WipeTarget.Account("a")) }
        cache.setAccount("a")
        assertNull(cache.peek(unsent), "signed out, and back all the same")
    }

    /** The partition is still to be deleted, so the account works from memory; what it writes there is not what was given up. */
    @Test
    fun whatAnAccountWithoutAStoreWroteIsKeptThoughItsPartitionIsOwed() = runTest {
        val factory = DurableMemoryFactory()
        val cache = cache(factory)
        cache.setAccount("a")
        cache.write(unsent, "given up")
        factory.onDestroy = { if (it == PartitionId.account("a")) error("the file is busy") }
        assertFails { cache.wipe(WipeTarget.Account("a")) }
        assertFails { cache.setAccount("a") }
        cache.setAccountUnstored("a")
        cache.write(spec("chat", "drafts", local = true), "new")
        runCatching { cache.taken("a", by = "b") }
        factory.onDestroy = {}
        cache.setAccount("a")
        assertEquals("new", cache.peek(spec("chat", "drafts", local = true))?.data)
        assertNull(cache.peek(unsent), "signed out, and back all the same")
    }

    @Test
    fun whatTheStorageHasOfAnAccountThatWorkedWithoutItIsKeptToo() = runTest {
        val factory = DurableMemoryFactory()
        cache(factory).apply { setAccount("a") }.apply { write(unsent, "from a") }.close()
        val cache = cache(factory)
        factory.onOpen = { if (it == PartitionId.account("a")) error("busy") }
        assertFails { cache.setAccount("a") }
        cache.setAccountUnstored("a")
        factory.onOpen = {}
        cache.taken("a", by = "b")
        cache.setAccount("a")
        assertEquals("from a", cache.peek(unsent)?.data)
    }

    @Test
    fun anAccountThatFallsBackToMemoryIsReportedWithTheCause() = runTest {
        val factory = DurableMemoryFactory()
        val seen = RecordingObserver()
        val cache = newCache(backgroundScope, clock, factory, observer = seen)
        factory.onOpen = { error("disk full") }
        assertFails { cache.setAccount("a") }
        cache.setAccountUnstored("a")
        val failed = seen.events.filterIsInstance<CacheEvent.StorageFailed>().single()
        assertEquals("opening ${PartitionId.account("a").name}", failed.operation)
        assertEquals("disk full", failed.cause.message)
        // Asked for without a failure of its own, there is nothing to report.
        assertFails { cache.setAccount("a2") }
        cache.setAccountUnstored("b")
        assertEquals(1, seen.events.filterIsInstance<CacheEvent.StorageFailed>().size)
    }

    @Test
    fun aHeldPartitionIsNamedAndParsed() {
        val held = PartitionId.held("a")
        assertEquals(held, PartitionId.parse(held.name))
        assertTrue(held.isHeld && held.isAccount && !held.isWorkspace)
        assertFalse(PartitionId.account("a").isHeld)
    }
}
