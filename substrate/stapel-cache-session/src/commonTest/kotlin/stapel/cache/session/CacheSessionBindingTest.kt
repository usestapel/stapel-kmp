@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.cache.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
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
import stapel.network.SessionMode
import stapel.runtime.DeviceOnlyStore
import stapel.session.CookieStatus
import stapel.session.Erasure
import stapel.session.SessionConfig
import stapel.session.SessionHint
import stapel.session.TokenRefresher
import stapel.session.RefreshOutcome
import stapel.session.SessionDependencies
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import stapel.wire.CacheKey
import kotlin.coroutines.CoroutineContext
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

    private fun TestScope.session(
        stored: TokenPair? = null,
        vault: TokenVault = InMemoryTokenVault(stored?.let { StoredSession(it, SessionKind.Authenticated) }),
        marks: DeviceOnlyStore? = null,
    ): SessionManager = SessionManager(
        SessionDependencies(
            vault = vault,
            scope = backgroundScope,
            clock = clock,
            signOutMarks = marks,
        ),
        refresher = { RefreshOutcome.Transient("offline in tests") },
        config = stapel.session.SessionConfig(mode = stapel.network.SessionMode.BearerTokens),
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

    /** Another account took over, or the bearer session expired: what was not sent waits for its account. Any other end deletes it. */
    @Test
    fun anAccountChangeAndAnExpiryKeepWhatWasNotSent() = runTest {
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
            assertEquals(if (cause == SessionEnd.AccountChanged || cause == SessionEnd.Expired) "from 7" else null, cache.peek(unsent)?.data, "$cause")
            assertNull(cache.peek(me), "$cause")
            binding.close()
        }
    }

    /** 7's session expired and the person signed out of it: what was set aside for 7 goes, and 8, signed in since, keeps its own. */
    @Test
    fun whatWasSetAsideAndThenGivenUpIsDeleted() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        for (next in listOf(null, 8)) {
            val factory = KeepingFactory()
            val cache = cache(backgroundScope, factory)
            val session = session(stored = tokens(7))
            val binding = CacheSessionBinding(cache, session, backgroundScope)
            session.restore()
            runCurrent()
            val expired = (session.state.value as SessionState.Authenticated).generation
            cache.write(unsent, "from 7")
            assertTrue(session.sessionLost(SessionEnd.Expired))
            next?.let {
                session.adopt(tokens(it), SessionKind.Authenticated)
                runCurrent()
                cache.write(unsent, "from 8")
            }
            session.signingOut(expired) {}
            runCurrent()
            assertEquals(listOfNotNull(next?.let { PartitionId.account("8") }), factory.listPartitions())
            if (next != null) assertEquals("from 8", cache.peek(unsent)?.data)
            binding.close()
        }
    }

    /** A guest cannot sign in again, so nothing waits for it. */
    @Test
    fun anExpiredGuestLeavesNothing() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session()
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        session.adopt(tokens(7), SessionKind.Anonymous)
        runCurrent()
        cache.write(unsent, "from a guest")
        assertTrue(session.sessionLost(SessionEnd.Expired))
        runCurrent()
        assertEquals(emptyList(), factory.listPartitions())
    }

    /** Expired, then a restart with nobody signed in, then a sign-out of another account: the account is back and so is what it wrote. */
    @Test
    fun whatAnExpiredSessionLeftSurvivesARestartUntilItsAccountIsBack() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        val factory = KeepingFactory()
        val before = cache(backgroundScope, factory)
        val expiring = session(stored = tokens(7))
        val first = CacheSessionBinding(before, expiring, backgroundScope)
        expiring.restore()
        runCurrent()
        before.write(unsent, "from 7")
        assertTrue(expiring.sessionLost(SessionEnd.Expired))
        runCurrent()
        assertEquals(listOf(PartitionId.held("7")), factory.listPartitions())
        first.close()

        val cache = cache(backgroundScope, factory)
        val session = session(stored = null)
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        session.adopt(tokens(8), SessionKind.Authenticated)
        runCurrent()
        assertNull(cache.peek(unsent), "8 reads what 7 wrote")
        session.logout()
        session.adopt(tokens(7), SessionKind.Authenticated)
        runCurrent()
        assertEquals("from 7", cache.peek(unsent)?.data, "7's message is lost with its session")
        session.logout()
        runCurrent()
        assertEquals(emptyList(), factory.listPartitions(), "7 signed out, and its messages are still here")
    }

    /** Under cookies another tab's sign-out arrives as an expiry: what the person gave up there must not be sent later. */
    @Test
    fun anExpiredCookieSessionDeletesWhatWasNotSent() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = SessionManager(
            SessionDependencies(vault = InMemoryTokenVault(), scope = backgroundScope, clock = clock),
            { RefreshOutcome.Transient("tests") },
            stapel.session.SessionConfig(mode = stapel.network.SessionMode.HttpOnlyCookies),
        )
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        session.adopt(tokens(7), SessionKind.Authenticated)
        runCurrent()
        cache.write(unsent, "from 7")
        assertTrue(session.sessionLost(SessionEnd.Expired))
        runCurrent()
        assertEquals(emptyList(), factory.listPartitions())
        session.adopt(tokens(7), SessionKind.Authenticated)
        runCurrent()
        assertNull(cache.peek(unsent), "discarded in another tab, sent from this one")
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

    /** Nothing of the binding has run yet when [SessionManager.adopt] returns: the narrowest look at the new account. */
    @Test
    fun aSignInOverALiveSessionIsNamedOnlyWhenNothingReadsOrWritesTheAccountBefore() = runTest {
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        cache.write(me, "me-7")
        val seen = mutableListOf<String?>()
        backgroundScope.launch(Dispatchers.Unconfined) {
            session.state.collect { if ((it as? SessionState.Authenticated)?.accountId == "8") seen += cache.peek(me)?.data }
        }

        session.adopt(tokens(8), SessionKind.Authenticated)
        assertEquals(listOf<String?>(null), seen, "8 reads 7's entry the moment it is named")
        assertNull(cache.peek(me), "8 reads 7's entry")
    }

    @Test
    fun whatTheNewAccountWritesAtOnceIsInItsOwnPartition() = runTest {
        val draft = QuerySpec(CacheKey.of("chat", "draft"), String.serializer(), "d-v1", local = true)
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        cache.write(me, "me-7")

        session.adopt(tokens(8), SessionKind.Authenticated)
        val answer = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { cache.get(me) { StapelResult.Ok("me-8") } }
        val writing = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { cache.write(draft, "from 8") }
        runCurrent()
        assertTrue(answer.isCompleted && writing.isCompleted)
        for (key in listOf(me.key, draft.key)) {
            val old = factory.open(PartitionId.account("7")).entries.get(key.storageKey)
            assertTrue("8" !in old?.payload?.decodeToString().orEmpty(), "$key of 8 is in 7's partition")
        }
        assertEquals("me-8", cache.peek(me)?.data)
        assertEquals("from 8", cache.peek(draft)?.data, "8's draft is lost")
    }

    @Test
    fun aSignInOverALiveSessionEndsItWithItsHooks() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        val ends = mutableListOf<SessionEnd>()
        session.registerLogoutHook { ends += it }
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        cache.write(me, "me-7")
        cache.write(unsent, "from 7")

        session.adopt(tokens(8), SessionKind.Authenticated)
        runCurrent()
        assertEquals(listOf(SessionEnd.AccountChanged), ends)
        assertFalse(PartitionId.account("7") in factory.listPartitions(), "7's data is still on the device")
        assertNull(cache.peek(unsent), "8 reads what 7 wrote")

        session.adopt(tokens(7), SessionKind.Authenticated)
        runCurrent()
        assertEquals("from 7", cache.peek(unsent)?.data, "7's unsent entry is lost")
        assertNull(cache.peek(me))
    }

    /** "Signed out" reaches the binding while the next account is being announced: it is over, and opens nothing for nobody. */
    @Test
    fun aSignedOutThatComesLateDoesNotUndoTheWaitForTheNextAccount() = runTest {
        val queue = ArrayDeque<Runnable>()
        val late = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = queue.addLast(block)
        }
        val drain = { while (queue.isNotEmpty()) queue.removeFirst().run() }
        val closing = CompletableDeferred<Unit>()
        val named = mutableListOf<String?>()
        val inner = cache(backgroundScope, KeepingFactory())
        val cache = object : ManagedStapelCache by inner {
            override suspend fun expectAccount() {
                closing.await()
                named.clear()
                inner.expectAccount()
            }

            override suspend fun setAccount(accountId: String?) {
                named += accountId
                inner.setAccount(accountId)
            }
        }
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, CoroutineScope(backgroundScope.coroutineContext + late))
        session.restore()
        repeat(3) { drain(); runCurrent() }
        assertEquals<List<String?>>(listOf("7"), named)
        session.logout()
        val adopting = backgroundScope.launch { session.adopt(tokens(8), SessionKind.Authenticated) }
        runCurrent()
        drain()
        closing.complete(Unit)
        repeat(3) { runCurrent(); drain() }
        assertTrue(adopting.isCompleted)
        assertEquals<List<String?>>(listOf("8"), named)
    }

    /**
     * The binding hears of 7 only when 8 is already taking over: while 7's hooks run, or while 8 is being announced. 7's
     * partition stays closed and is wiped as after any switch.
     */
    @Test
    fun anAccountHeardOfLateIsNotOpenedForTheNext() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        for (duringHooks in listOf(true, false)) for (coldStart in listOf(true, false)) {
            val case = "during the hooks: $duringHooks, cold start: $coldStart"
            val factory = KeepingFactory()
            val before = cache(backgroundScope, factory)
            before.setAccount("7")
            before.write(me, "me-7")
            before.write(unsent, "from 7")
            before.setAccount(null)

            val queue = ArrayDeque<Runnable>()
            val late = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) = queue.addLast(block)
            }
            val drain = { while (queue.isNotEmpty()) queue.removeFirst().run() }
            val gate = CompletableDeferred<Unit>()
            val named = mutableListOf<String?>()
            var holds = false
            val inner = cache(backgroundScope, factory)
            val cache = object : ManagedStapelCache by inner {
                override suspend fun expectAccount() {
                    if (holds && !duringHooks) gate.await()
                    inner.expectAccount()
                }

                override suspend fun setAccount(accountId: String?) {
                    if (accountId != null) named += accountId
                    inner.setAccount(accountId)
                }
            }
            val session = session(stored = tokens(if (coldStart) 7 else 6))
            val binding = CacheSessionBinding(cache, session, CoroutineScope(backgroundScope.coroutineContext + late))
            session.restore()
            if (!coldStart) {
                // 6, then 7, then 8 in a row: the binding has followed 6 only, and 7's entries are of its own time.
                repeat(3) { drain(); runCurrent() }
                session.adopt(tokens(7), SessionKind.Authenticated)
                inner.setAccount("7")
                inner.write(me, "me-7")
                inner.write(unsent, "from 7")
                named.clear()
            }
            session.registerLogoutHook { if (duringHooks) gate.await() }
            holds = true
            val adopting = backgroundScope.launch { session.adopt(tokens(8), SessionKind.Authenticated) }
            runCurrent()
            drain()
            runCurrent()
            assertFalse(adopting.isCompleted, case)
            gate.complete(Unit)
            repeat(3) { runCurrent(); drain() }
            assertTrue(adopting.isCompleted, case)

            assertEquals<List<String?>>(listOf("8"), named, "7's partition is open under 8, $case")
            assertNull(cache.peek(me), case)
            assertNull(cache.peek(unsent), case)
            assertEquals(listOf(PartitionId.held("7")), factory.listPartitions() - PartitionId.account("8"), case)
            val back = backgroundScope.launch { session.adopt(tokens(7), SessionKind.Authenticated) }
            repeat(3) { runCurrent(); drain() }
            assertTrue(back.isCompleted, case)
            assertEquals("from 7", cache.peek(unsent)?.data, "7's unsent entry is lost, $case")
            assertNull(cache.peek(me), case)
            binding.close()
        }
    }

    /** A pair that names no account ends nothing, so no hook says that 7 is over; it still opens nothing for the next. */
    @Test
    fun anAccountHeardOfLateIsNotOpenedForASessionThatNamesNone() = runTest {
        val queue = ArrayDeque<Runnable>()
        val late = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = queue.addLast(block)
        }
        val drain = { while (queue.isNotEmpty()) queue.removeFirst().run() }
        val gate = CompletableDeferred<Unit>()
        val named = mutableListOf<String?>()
        val inner = cache(backgroundScope, KeepingFactory())
        val cache = object : ManagedStapelCache by inner {
            override suspend fun expectAccount() {
                gate.await()
                inner.expectAccount()
            }

            override suspend fun setAccount(accountId: String?) {
                named += accountId
                inner.setAccount(accountId)
            }
        }
        val session = session(stored = tokens(7))
        CacheSessionBinding(cache, session, CoroutineScope(backgroundScope.coroutineContext + late))
        session.restore()
        backgroundScope.launch { session.adopt(TokenPair(jwt("{\"exp\":4102444800}"), "refresh"), SessionKind.Authenticated) }
        runCurrent()
        drain()
        gate.complete(Unit)
        repeat(3) { runCurrent(); drain() }
        assertEquals(listOf<String?>(null), named)
    }

    /** The same lateness when the person signs out: what the start would have opened is wiped all the same. */
    @Test
    fun aSignOutBeforeTheBindingHeardOfTheAccountWipesIt() = runTest {
        val factory = KeepingFactory()
        val before = cache(backgroundScope, factory)
        before.setAccount("7")
        before.write(me, "me-7")
        before.setAccount(null)
        val cache = cache(backgroundScope, factory)
        val session = session(stored = tokens(7))
        val never = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        }
        CacheSessionBinding(cache, session, CoroutineScope(backgroundScope.coroutineContext + never))
        val seen = mutableListOf<List<PartitionId>>()
        session.restore()
        backgroundScope.launch(Dispatchers.Unconfined) {
            session.state.collect { if (it is SessionState.Unauthenticated) seen += factory.listPartitions() }
        }
        session.logout()
        assertEquals(listOf(emptyList()), seen, "signed out is published over 7's data")
    }

    /**
     * The limit of a cookie session, as it is: a read names no account, so between another tab's sign-in and this tab's next
     * look at the cookies the answer is the other account's and is kept as this one's. The look that finds it deletes it, and
     * an answer still on its way then lands nowhere.
     */
    @Test
    fun aReadBetweenAnotherTabsSignInAndTheNextLookIsGoneWithTheLook() = runTest {
        val factory = KeepingFactory()
        val cache = cache(backgroundScope, factory)
        var cookies = 7
        val session = SessionManager(
            SessionDependencies(vault = InMemoryTokenVault(), scope = backgroundScope, clock = clock),
            object : stapel.session.TokenRefresher {
                override suspend fun refresh(current: TokenPair): RefreshOutcome = RefreshOutcome.Transient("not a cookie")
                override suspend fun refreshCookies(): RefreshOutcome = RefreshOutcome.Rotated(tokens(cookies))
                override suspend fun cookieStatus() = stapel.session.CookieStatus.Live("$cookies", SessionKind.Authenticated, true, null)
            },
            stapel.session.SessionConfig(mode = stapel.network.SessionMode.HttpOnlyCookies),
        )
        CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        val late = CompletableDeferred<Unit>()
        val other = QuerySpec(CacheKey.of("auth", "other"), String.serializer(), "o-v1")
        cookies = 8
        cache.get(me) { StapelResult.Ok("of $cookies") }
        assertEquals("of 8", cache.peek(me)?.data, "closed by a server that says whose an answer is: this limit can go")
        val reading = backgroundScope.launch { cache.observe(other) { late.await(); StapelResult.Ok("of 8") }.collect {} }
        runCurrent()
        session.recheck()
        reading.cancel()
        late.complete(Unit)
        runCurrent()
        assertNull(cache.peek(me))
        cookies = 7
        session.recheck()
        runCurrent()
        assertNull(cache.peek(me), "8's data is back as 7's")
        assertNull(cache.peek(other))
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
        assertEquals(listOf(PartitionId.account("8")), factory.listPartitions(), "7's data stays on the device")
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

    /** The start cannot read whether 7 signed out: what 7 holds is deleted only when it turns out that it did. */
    @Test
    fun aStartThatCannotTellWhetherTheAccountSignedOutDeletesNothing() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        for (then in listOf("7 signs in", "8 signs in, then 7", "recheck: not signed out", "recheck: signed out")) {
            var stored: StoredSession? = StoredSession(tokens(7), SessionKind.Authenticated)
            var stuck = true
            val vault = object : TokenVault {
                override suspend fun read() = stored?.let { VaultRead.Present(it) } ?: VaultRead.Empty

                override suspend fun write(session: StoredSession) {
                    stored = session
                }

                override suspend fun clear() {
                    check(!stuck) { "the vault is busy" }
                    stored = null
                }
            }
            val marks = mutableMapOf<String, String>()
            var locked = false
            val store = object : DeviceOnlyStore {
                override suspend fun read(key: String): String? {
                    check(!locked) { "locked" }
                    return marks[key]
                }

                override suspend fun write(key: String, value: String?) {
                    if (value == null) marks -= key else marks[key] = value
                }
            }
            if (then == "recheck: signed out") session(vault = vault, marks = store).apply { restore() }.logout()

            val factory = KeepingFactory()
            cache(backgroundScope, factory).apply { setAccount("7") }.apply { write(unsent, "from 7") }.write(me, "me v1")
            val cache = cache(backgroundScope, factory)
            stuck = false
            locked = true
            val session = session(vault = vault, marks = store)
            val binding = CacheSessionBinding(cache, session, backgroundScope)
            session.restore()
            runCurrent()
            assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.StorageLost, Erasure.Unknown), session.state.value, then)
            assertNull(cache.peek(unsent), "$then: nobody is signed in")
            assertTrue(PartitionId.account("7") in factory.listPartitions(), then)
            assertEquals("refresh-7", stored?.tokens?.refreshToken, then)

            locked = false
            if (then.startsWith("8")) {
                session.adopt(tokens(8), SessionKind.Authenticated)
                runCurrent()
                assertNull(cache.peek(unsent), then)
            }
            if (then.startsWith("recheck")) session.recheck() else session.adopt(tokens(7), SessionKind.Authenticated)
            runCurrent()
            if (then == "recheck: signed out") {
                assertEquals(emptyList(), factory.listPartitions(), then)
                assertNull(stored, then)
            } else {
                assertEquals("from 7", cache.peek(unsent)?.data, then)
                assertEquals(if (then.startsWith("8")) null else "me v1", cache.peek(me)?.data, then)
            }
            binding.close()
        }
    }

    /** The stored sign-in is lost for good, and nobody signed out: what was not sent waits for its account, what was read goes. */
    @Test
    fun aLostSignInKeepsWhatWasNotSent() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        val vault = object : TokenVault {
            override suspend fun read(): VaultRead = VaultRead.Unreadable("damaged", lost = true)

            override suspend fun write(session: StoredSession) = Unit

            override suspend fun clear() = Unit
        }
        val factory = KeepingFactory()
        cache(backgroundScope, factory).apply { setAccount("7") }.apply { write(unsent, "from 7") }.write(me, "me v1")
        val cache = cache(backgroundScope, factory)
        val session = session(vault = vault)
        val binding = CacheSessionBinding(cache, session, backgroundScope)
        session.restore()
        runCurrent()
        session.adopt(tokens(7), SessionKind.Authenticated)
        runCurrent()
        assertEquals("from 7", cache.peek(unsent)?.data)
        assertNull(cache.peek(me)?.data)
        binding.close()
    }

    /** The server will not renew this page's session: the start signs nobody out, so what was not sent waits. What was read goes. */
    @Test
    fun aStartThePageMayNotRenewKeepsWhatWasNotSent() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        for (unasked in listOf(true, false)) {
            val factory = KeepingFactory()
            cache(backgroundScope, factory).apply { setAccount("7") }.apply { write(unsent, "from 7") }.write(me, "me-7")
            val cache = cache(backgroundScope, factory)
            val session = SessionManager(
                SessionDependencies(InMemoryTokenVault(), backgroundScope, clock, hint = SessionHint { true }),
                object : TokenRefresher {
                    override suspend fun refresh(current: TokenPair): RefreshOutcome = error("no pair")

                    override suspend fun refreshCookies() = RefreshOutcome.Rejected(SessionEnd.Expired, unasked = unasked)
                },
                SessionConfig(mode = SessionMode.HttpOnlyCookies),
            )
            CacheSessionBinding(cache, session, backgroundScope)
            session.restore()
            runCurrent()
            assertFalse(PartitionId.account("7") in factory.listPartitions())
            session.adopt(tokens(7), SessionKind.Authenticated)
            runCurrent()
            assertEquals(if (unasked) "from 7" else null, cache.peek(unsent)?.data)
            assertNull(cache.peek(me))
        }
    }

    /** The same without a hint: an expired access cookie still leads to the refresh; "nobody" may be a sign-out elsewhere. */
    @Test
    fun aStartWithoutAHintKeepsOnlyWhatTheServerSaysNobodyChoseToEnd() = runTest {
        val unsent = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)
        for (known in listOf(true, false)) {
            val factory = KeepingFactory()
            cache(backgroundScope, factory).apply { setAccount("7") }.write(unsent, "from 7")
            val cache = cache(backgroundScope, factory)
            val session = SessionManager(
                SessionDependencies(InMemoryTokenVault(), backgroundScope, clock),
                object : TokenRefresher {
                    override suspend fun refresh(current: TokenPair): RefreshOutcome = error("no pair")

                    override suspend fun refreshCookies() = RefreshOutcome.Rejected(SessionEnd.Expired, unasked = true)

                    override suspend fun cookieStatus() = if (known) {
                        CookieStatus.Live("7", SessionKind.Authenticated, accessValid = false, accessExpiresAt = null)
                    } else {
                        CookieStatus.SignedOut
                    }
                },
                SessionConfig(mode = SessionMode.HttpOnlyCookies),
            )
            CacheSessionBinding(cache, session, backgroundScope)
            session.restore()
            runCurrent()
            session.adopt(tokens(7), SessionKind.Authenticated)
            runCurrent()
            assertEquals(if (known) "from 7" else null, cache.peek(unsent)?.data)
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
