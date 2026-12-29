@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.auth

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import stapel.auth.api.AuthApiClient
import stapel.auth.api.model.LogoutResponse
import stapel.auth.platform.AuthPlatform
import stapel.cache.CacheStoreFactory
import stapel.cache.ManagedStapelCache
import stapel.cache.MemoryCacheStoreFactory
import stapel.cache.PartitionId
import stapel.cache.PartitionStores
import stapel.cache.QuerySpec
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.session.CacheSessionBinding
import stapel.network.SessionMode
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.session.LogoutHook
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.ApiTransport
import stapel.wire.CacheKey
import stapel.wire.OperationCall
import stapel.wire.OperationSpec
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val SESSIONS_DESTROY = "auth_api_v1_sessions_destroy"

/** What the person agreed to lose is gone, however the session ends on the way; what nobody was asked about is kept. */
class GivenUpWorkTest {
    private val outbox = QuerySpec(CacheKey.of("chat", "outbox"), String.serializer(), "o-v1", local = true)

    /** An installed app whose refresh token the server no longer takes: the real session, cache binding and sign-out. */
    private inner class Phone(private val scope: TestScope, private val confirm: suspend Phone.() -> Boolean = { true }) {
        private val clock = scope.virtualTimeClock()
        private val server = FakeApiTransport().apply {
            on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
            on(SESSIONS_DESTROY) { FakeAnswer.Value(Unit) }
        }

        /** Operations the access token is refused for: the pipeline asks for another, and that is refused too. */
        val refused = mutableSetOf<String>()
        private val stores = Kept()
        val sessions: SessionManager = SessionManager(
            SessionDependencies(InMemoryTokenVault(), scope.backgroundScope, clock),
            TokenRefresher { RefreshOutcome.Rejected(SessionEnd.Expired) },
            SessionConfig(mode = SessionMode.BearerTokens),
        )
        val cache: ManagedStapelCache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope.backgroundScope, clock = clock, storeFactory = stores))
        private val transport = object : ApiTransport by server {
            override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
                if (spec.id in refused) sessions.refresh()
                return server.execute(spec, call)
            }
        }
        val auth = StapelAuth(
            AuthApiClient(transport), sessions, cache, scope.backgroundScope,
            AuthConfig(confirmSignOut = { confirm() }), AuthPlatform(), deviceId = { "device-0123456789abcdef" }, clock = clock,
        )

        /** Files of accounts, deleted as the chat deletes its recordings. */
        val files = mutableSetOf<String>()

        init {
            CacheSessionBinding(cache, sessions, scope.backgroundScope)
            sessions.registerLogoutHook(object : LogoutHook {
                override suspend fun onSessionEnd(cause: SessionEnd) {
                    if (!sessions.keepsUnsent(cause)) files -= (sessions.state.value as SessionState.Authenticated).accountId!!
                }

                override suspend fun onUnsentDiscarded(accountId: String) {
                    files -= accountId
                }
            })
        }

        suspend fun signIn(account: String, exp: Long = 4_000_000_000L) {
            sessions.adopt(TokenPair(jwt(account, exp = exp), "r-$account"), SessionKind.Authenticated)
            scope.runCurrent()
        }

        /** [account] signs in and leaves something unsent. */
        suspend fun writes(account: String, exp: Long = 4_000_000_000L): Phone {
            auth.session.restore()
            signIn(account, exp)
            cache.write(outbox, "from $account")
            files += account
            return this
        }

        suspend fun partitions(): List<PartitionId> = stores.listPartitions()

        suspend fun assertGone(case: String) {
            scope.runCurrent()
            assertEquals(emptyList(), partitions(), "$case: held")
            assertEquals(emptySet(), files, "$case: files")
            signIn("a")
            assertNull(cache.peek(outbox), "$case: sent at the next sign-in")
        }
    }

    @Test
    fun aSignOutWhoseRefreshIsRefusedDeletesWhatWasGivenUp() = runTest {
        for (everywhere in listOf(false, true)) {
            val phone = Phone(this).writes("a", exp = 1)
            phone.auth.signOut(everywhere)
            assertEquals(SessionState.Unauthenticated(SessionEnd.Logout), phone.sessions.state.value)
            phone.assertGone("everywhere=$everywhere")
        }
        val phone = Phone(this).writes("a", exp = 1)
        phone.auth.session.logout()
        phone.assertGone("logout()")
    }

    @Test
    fun aSessionThatExpiresWhileThePersonIsAskedDeletesWhatWasGivenUp() = runTest {
        for (everywhere in listOf(false, true)) {
            val phone = Phone(this) { true.also { sessions.sessionLost(SessionEnd.Expired) } }.writes("a")
            phone.auth.signOut(everywhere)
            phone.assertGone("everywhere=$everywhere")
        }
    }

    @Test
    fun aSignOutEverywhereThatIsRefusedDeletesWhatWasGivenUp() = runTest {
        for (asked in listOf(false, true)) {
            val phone = Phone(this).writes("a").apply { refused += SESSIONS_DESTROY }
            if (asked) phone.auth.signOut(everywhere = true) else phone.auth.session.logoutEverywhere()
            phone.assertGone("asked=$asked")
        }
    }

    @Test
    fun aRevocationRefusedAfterTheFarewellDeletesWhatWasGivenUp() = runTest {
        val phone = Phone(this).writes("a").apply { refused += Ops.LOGOUT }
        phone.auth.signOut()
        assertEquals(SessionState.Unauthenticated(SessionEnd.Logout), phone.sessions.state.value)
        phone.assertGone("revoke")
    }

    /** Nobody agreed to lose anything. */
    @Test
    fun aNoAfterTheSessionExpiredKeepsWhatWasNotSent() = runTest {
        val phone = Phone(this) { false.also { sessions.sessionLost(SessionEnd.Expired) } }.writes("a")
        assertNull(phone.auth.signOut())
        runCurrent()
        assertEquals(listOf(PartitionId.held("a")), phone.partitions())
        assertEquals(setOf("a"), phone.files)
        phone.signIn("a")
        assertEquals("from a", phone.cache.peek(outbox)?.data)
    }

    /** The yes was about a, which expired meanwhile; b, signed in by then, loses nothing. */
    @Test
    fun givingUpOneAccountsWorkLeavesTheNextOnes() = runTest {
        val phone = Phone(this) {
            sessions.sessionLost(SessionEnd.Expired)
            signIn("b")
            cache.write(outbox, "from b")
            files += "b"
            true
        }.writes("a")
        phone.auth.signOut()
        runCurrent()
        assertEquals("b", (phone.sessions.state.value as SessionState.Authenticated).accountId)
        assertEquals("from b", phone.cache.peek(outbox)?.data)
        assertEquals(setOf("b"), phone.files)
        assertEquals(listOf(PartitionId.account("b")), phone.partitions())
    }
}

/** Memory storage that keeps a partition across close, like files on disk. */
private class Kept : CacheStoreFactory {
    private val inner = MemoryCacheStoreFactory()
    private val open = mutableMapOf<PartitionId, PartitionStores>()
    override val durable: Boolean get() = true

    override suspend fun open(partition: PartitionId): PartitionStores =
        open.getOrPut(partition) { inner.open(partition) }.let { PartitionStores(it.entries, it.lists) {} }

    override suspend fun destroy(partition: PartitionId) {
        open.remove(partition)
        inner.destroy(partition)
    }

    override suspend fun listPartitions(): List<PartitionId> = inner.listPartitions()
}
