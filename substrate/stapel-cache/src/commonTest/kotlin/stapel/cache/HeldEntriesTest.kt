@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.cache

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    @Test
    fun aHeldPartitionIsNamedAndParsed() {
        val held = PartitionId.held("a")
        assertEquals(held, PartitionId.parse(held.name))
        assertTrue(held.isHeld && held.isAccount && !held.isWorkspace)
        assertFalse(PartitionId.account("a").isHeld)
    }
}
