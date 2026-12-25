@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.cache.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import stapel.cache.ManagedStapelCache
import stapel.cache.MemoryCacheStoreFactory
import stapel.cache.PartitionId
import stapel.cache.QuerySpec
import stapel.cache.ReadPolicy
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.StoredEntry
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.session.RefreshOutcome
import stapel.session.SessionDependencies
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.wire.CacheKey
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class CacheSessionBindingTest {
    private val clock = object : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(1_700_000_000_000)
    }
    private val me = QuerySpec(
        CacheKey.of("auth", "me"),
        String.serializer(),
        "me-v1",
        ReadPolicy.StaleWhileRevalidate(Duration.ZERO, Duration.INFINITE),
    )

    private fun jwt(claims: String): String {
        val b64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        return b64.encode("{\"alg\":\"none\"}".encodeToByteArray()) + "." + b64.encode(claims.encodeToByteArray()) + ".sig"
    }

    private fun tokens(userId: Int) = TokenPair(jwt("{\"user_id\":$userId,\"exp\":4102444800}"), "refresh-$userId")

    private fun TestScope.session(stored: TokenPair? = null): SessionManager = SessionManager(
        SessionDependencies(
            vault = InMemoryTokenVault(stored?.let { StoredSession(it, SessionKind.Authenticated) }),
            scope = backgroundScope,
            clock = clock,
        ),
        refresher = { RefreshOutcome.Transient("offline in tests") },
    )

    private fun cache(scope: CoroutineScope, factory: stapel.cache.CacheStoreFactory): ManagedStapelCache =
        StapelCache(StapelCacheConfig(json = Json, scope = scope, clock = clock, storeFactory = factory))

    @Test
    fun userReadsWaitWhileTheSessionInitializes() = runTest {
        val factory = MemoryCacheStoreFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        var fetches = 0
        val out = mutableListOf<Resource<String>>()
        backgroundScope.launch { cache.observe(me) { fetches++; StapelResult.Ok("me") }.collect { out += it } }
        runCurrent()
        assertEquals(listOf<Resource<String>>(Resource.Loading), out)
        assertEquals(0, fetches, "a user read ran before the session was known")

        session.restore()
        runCurrent()
        assertEquals(1, fetches)
        assertEquals("me", (out.last() as Resource.Ready).data)
        assertEquals(listOf(PartitionId.account("7")), factory.listPartitions())
    }

    @Test
    fun coldStartPaintsTheLastKnownValueOfTheStoredAccount() = runTest {
        val factory = MemoryCacheStoreFactory()
        // Previous process: account 7 cached "me v1" (the store handle stays open = still on disk).
        val previous = factory.open(PartitionId.account("7"))
        val seed = cache(backgroundScope, factory)
        seed.setAccount("7")
        seed.write(me, "me v1")

        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        val out = mutableListOf<Resource<String>>()
        backgroundScope.launch { cache.observe(me) { StapelResult.Ok("me v2") }.collect { out += it } }
        runCurrent()
        assertEquals("me v1", (out.first() as Resource.Ready).data, "first paint is not the last known value")
        assertEquals("me v2", (out.last() as Resource.Ready).data)
        previous.close()
    }

    @Test
    fun logoutWipesThePartitionBeforeSignedOutIsPublished() = runTest {
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        cache.write(me, "me v1")
        assertEquals(listOf(PartitionId.account("7")), factory.listPartitions(), "inversion guard")

        var seenAtSignedOut: List<PartitionId>? = null
        backgroundScope.launch {
            session.state.collect { if (it is SessionState.Unauthenticated) seenAtSignedOut = factory.listPartitions() }
        }
        runCurrent()
        session.logout()
        runCurrent()
        assertEquals(emptyList(), seenAtSignedOut, "account data still present when signed-out was published")
        assertNull(cache.peek(me))
    }

    @Test
    fun theWipeDoesNotWaitForAnAppHookThatHangsAndIsDoneBeforeSignedOutIsPublished() = runTest {
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        // An app hook registered BEFORE the binding: hooks start together, so it cannot hold the wipe back.
        session.registerLogoutHook { kotlinx.coroutines.awaitCancellation() }
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        cache.write(me, "me v1")
        val out = backgroundScope.launch { session.logout() }
        runCurrent()
        assertEquals(emptyList(), factory.listPartitions(), "the wipe waited for the hanging hook")
        assertTrue(session.state.value is SessionState.Authenticated, "signed-out is published only once the hooks are done or cut off")
        advanceTimeBy(stapel.session.SessionConfig().logoutHookTimeout + 1.milliseconds)
        runCurrent()
        assertTrue(out.isCompleted)
        assertEquals(SessionState.Unauthenticated(SessionEnd.Logout), session.state.value)
    }

    @Test
    fun everySessionEndWipes() = runTest {
        for (cause in listOf(SessionEnd.Expired, SessionEnd.Revoked, SessionEnd.StorageLost)) {
            val factory = KeepingFactory()
            val cache = cache(backgroundScope, factory)
            val session = session(stored = tokens(7))
            val binding = CacheSessionBinding(cache, session, backgroundScope)
            session.restore()
            runCurrent()
            cache.write(me, "me v1")
            assertTrue(session.sessionLost(cause))
            runCurrent()
            assertEquals(emptyList(), factory.listPartitions(), "partition kept after $cause")
            binding.close()
        }
    }

    /** Another account took over: what this one had not sent waits for it. Any other end deletes it. */
    @Test
    fun onlyAnAccountChangeKeepsWhatWasNotSent() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        for (cause in listOf(SessionEnd.AccountChanged, SessionEnd.Logout, SessionEnd.Expired, SessionEnd.Revoked)) {
            val factory = KeepingFactory()
            val cache = cache(backgroundScope, factory)
            val session = session(stored = tokens(7))
            val binding = CacheSessionBinding(cache, session, backgroundScope)
            session.restore()
            runCurrent()
            cache.write(unsent, "from 7")
            cache.write(me, "me v1")
            assertTrue(session.sessionLost(cause))
            session.adopt(tokens(8), SessionKind.Authenticated)
            runCurrent()
            assertNull(cache.peek(unsent), "8 reads what 7 wrote")
            session.logout()
            session.adopt(tokens(7), SessionKind.Authenticated)
            runCurrent()
            assertEquals(if (cause == SessionEnd.AccountChanged) "from 7" else null, cache.peek(unsent)?.data, "$cause")
            assertNull(cache.peek(me), "$cause")
            binding.close()
        }
    }

    @Test
    fun aStuckWriteDoesNotKeepTheNextAccountWaiting() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        cache.write(unsent, "from 7")
        val stuck = CompletableDeferred<Unit>()
        factory.onPut = { if ("late" in it.payload.decodeToString()) stuck.await() }
        backgroundScope.launch { cache.write(unsent, "late") }
        runCurrent()
        val before = testScheduler.currentTime
        assertTrue(session.sessionLost(SessionEnd.AccountChanged))
        val took = testScheduler.currentTime - before
        val left = factory.listPartitions()
        stuck.complete(Unit)
        assertTrue(took < stapel.session.SessionConfig().logoutHookTimeout.inWholeMilliseconds, "cut off by the budget")
        assertEquals(listOf(PartitionId.held("7")), left)
        session.adopt(tokens(7), SessionKind.Authenticated)
        runCurrent()
        assertEquals("from 7", cache.peek(unsent)?.data)
    }

    /** What it queues carries its name: an entry of nobody would never be sent. */
    @Test
    fun anAccountWithoutAStoredCacheIsStillNamed() = runTest {
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        factory.onOpen = { error("disk full") }
        session.restore()
        advanceTimeBy(4.seconds)
        runCurrent()
        assertEquals("7", cache.bind(QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)).accountId)
    }

    @Test
    fun signingInAsAnotherAccountSwitchesThePartition() = runTest {
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        cache.write(me, "me-7")

        session.adopt(tokens(8), SessionKind.Authenticated)
        runCurrent()
        assertNull(cache.peek(me), "account 8 sees account 7's data")
        cache.write(me, "me-8")
        // The switch is not a session end: account 7's partition is not wiped.
        assertEquals(setOf(PartitionId.account("7"), PartitionId.account("8")), factory.listPartitions().toSet())
    }

    @Test
    fun orphanPartitionsAreWipedOnFirstSettle() = runTest {
        val factory = MemoryCacheStoreFactory()
        val orphan = factory.open(PartitionId.account("9"))
        orphan.entries.put(StoredEntry("auth\u001Fme\u001F", "auth", byteArrayOf(1), "h", 0, false))
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        cache.write(me, "me-7")
        assertEquals(listOf(PartitionId.account("7")), factory.listPartitions())
    }

    /** The account changed while the app was closed; with nobody signed in, a sign-out may have been cut off. */
    @Test
    fun aColdStartAsAnotherAccountKeepsWhatWasNotSentAndOneWithoutASessionDoesNot() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        for (starts in listOf(tokens(8), null)) {
            val factory = KeepingFactory()
            cache(backgroundScope, factory).apply { setAccount("7") }.write(unsent, "from 7")
            val cache = cache(backgroundScope, factory)
            val session = session(stored = starts)
            val binding = CacheSessionBinding(cache, session, backgroundScope)
            session.restore()
            runCurrent()
            assertNull(cache.peek(unsent), "8 reads what 7 wrote")
            assertFalse(PartitionId.account("7") in factory.listPartitions())
            session.adopt(tokens(7), SessionKind.Authenticated)
            runCurrent()
            assertEquals(if (starts != null) "from 7" else null, cache.peek(unsent)?.data)
            binding.close()
        }
    }

    @Test
    fun anAccountThatWorksWithoutItsStoredCacheIsReported() = runTest {
        val factory = KeepingFactory()
        val failed = mutableListOf<stapel.cache.CacheEvent.StorageFailed>()
        val cache = StapelCache(
            StapelCacheConfig(
                json = Json, scope = backgroundScope, clock = clock, storeFactory = factory,
                observer = { if (it is stapel.cache.CacheEvent.StorageFailed) failed += it },
            ),
        )
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        factory.onOpen = { error("disk full") }
        session.restore()
        advanceTimeBy(4.seconds)
        runCurrent()
        assertEquals(listOf("opening ${PartitionId.account("7").name}"), failed.map { it.operation })
    }

    @Test
    fun noSessionAtStartWipesEveryAccountPartition() = runTest {
        val factory = MemoryCacheStoreFactory()
        factory.open(PartitionId.account("9")).entries.put(StoredEntry("k\u001F", "k", byteArrayOf(1), "h", 0, false))
        val cache = cache(backgroundScope, factory)
        val session = session(stored = null)
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        assertEquals(emptyList(), factory.listPartitions())
        // Signed out: user reads go to the network and are not kept.
        assertEquals(StapelResult.Ok("x"), cache.get(me) { StapelResult.Ok("x") })
        assertEquals(emptyList(), factory.listPartitions())
    }

    @Test
    fun anAccountWhoseLastWipeCannotBeFinishedWorksWithoutItsOldData() = runTest {
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        cache.write(me, "me v1")
        factory.onDestroy = { error("the file is busy") }
        session.logout()
        runCurrent()
        session.adopt(tokens(7), SessionKind.Authenticated)
        runCurrent()
        assertNull(cache.peek(me), "the data of the session that ended is back")
        advanceTimeBy(4.seconds)
        runCurrent()
        assertEquals(StapelResult.Ok("me v2"), cache.get(me) { StapelResult.Ok("me v2") })

        factory.onDestroy = {}
        session.logout()
        runCurrent()
        assertEquals(emptyList(), factory.listPartitions())
    }

    @Test
    fun anAccountWhoseLastWipeEndsLateGetsItsStoredCacheBackAndLosesNoWrite() = runTest {
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        cache.write(me, "me v1")
        factory.onDestroy = { error("the file is busy") }
        session.logout()
        runCurrent()
        session.adopt(tokens(7), SessionKind.Authenticated)
        runCurrent()
        val outbox = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o1", local = true)
        val queued = backgroundScope.launch { cache.write(outbox, "queued") }
        runCurrent()
        factory.onDestroy = {}
        advanceTimeBy(4.seconds)
        runCurrent()
        assertTrue(queued.isCompleted)
        assertEquals("queued", cache.peek(outbox)?.data, "what was written meanwhile is lost")
        val stored = factory.open(PartitionId.account("7")).entries
        assertTrue(outbox.key.storageKey in stored.keys(""), "the session goes on without a stored cache")
    }

    @Test
    fun aLogoutThatRunsOutOfTimeWhileThePartitionOpensStillWipes() = runTest {
        val factory = KeepingFactory()
        factory.open(PartitionId.account("7")).entries.put(StoredEntry("auth\u001Fme\u001F", "auth", "me v1".encodeToByteArray(), "me-v1", 1, false))
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        factory.onOpen = { delay(10.seconds) }
        session.restore()
        runCurrent()
        val out = backgroundScope.launch { session.logout() }
        advanceTimeBy(4.seconds)
        runCurrent()
        assertTrue(out.isCompleted, "inversion guard: the session waited for the wipe")
        advanceTimeBy(30.seconds)
        runCurrent()
        assertEquals(emptyList(), factory.listPartitions(), "a sign-out cut off left the account's data")
    }

    @Test
    fun closedBindingNoLongerFollows() = runTest {
        val factory = MemoryCacheStoreFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope).close()
        session.restore()
        runCurrent()
        assertEquals(emptyList(), factory.listPartitions())
        assertIs<SessionState.Authenticated>(session.state.value)
    }

    @Test
    fun theAccountIsWhatTheSessionPublishesNotAGuessFromOtherClaims() = runTest {
        val factory = MemoryCacheStoreFactory()
        val cache = cache(backgroundScope, factory)
        // Inversion: a token naming the user only under `sub` opens no account partition.
        val session = session(stored = TokenPair(jwt("{\"sub\":\"abc\",\"exp\":4102444800}"), "r"))
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        assertEquals(SessionState.Authenticated(1, null), session.state.value)
        assertEquals(emptyList(), factory.listPartitions())
    }
}

/** Memory storage that keeps a partition across close, like files on disk. */
private class KeepingFactory : stapel.cache.CacheStoreFactory {
    private val inner = MemoryCacheStoreFactory()
    private val open = mutableMapOf<PartitionId, stapel.cache.PartitionStores>()
    var onDestroy: () -> Unit = {}
    var onOpen: suspend () -> Unit = {}
    var onPut: suspend (StoredEntry) -> Unit = {}
    override val durable: Boolean get() = true
    override suspend fun open(partition: PartitionId): stapel.cache.PartitionStores {
        onOpen()
        return open.getOrPut(partition) { inner.open(partition) }.let {
            val entries = object : stapel.cache.CacheStore by it.entries {
                override suspend fun put(entry: StoredEntry) {
                    onPut(entry)
                    it.entries.put(entry)
                }
            }
            stapel.cache.PartitionStores(entries, it.lists, close = {})
        }
    }

    override suspend fun destroy(partition: PartitionId) {
        onDestroy()
        open.remove(partition)
        inner.destroy(partition)
    }
    override suspend fun listPartitions(): List<PartitionId> = inner.listPartitions()
}
