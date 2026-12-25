package stapel.auth

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.auth.api.AuthApiClient
import stapel.auth.api.model.AuthResponse
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.LogoutResponse
import stapel.auth.model.RemovedCredential
import stapel.cache.CacheStoreFactory
import stapel.cache.MemoryCacheStoreFactory
import stapel.cache.PartitionId
import stapel.cache.PartitionStores
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.session.CacheSessionBinding
import stapel.session.RefreshOutcome
import stapel.session.SessionDependencies
import stapel.session.SessionManager
import stapel.session.TokenRefresher
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** A store that outlives the "process" using it: a closed partition keeps what was written. */
private class Disk : CacheStoreFactory {
    private val files = MemoryCacheStoreFactory()
    override val durable: Boolean get() = true
    override suspend fun open(partition: PartitionId): PartitionStores = files.open(partition).let { PartitionStores(it.entries, it.lists, close = {}) }
    override suspend fun destroy(partition: PartitionId) = files.destroy(partition)
    override suspend fun listPartitions(): List<PartitionId> = files.listPartitions()
}

/** The notices of a sign-in across restarts and accounts. */
@OptIn(ExperimentalCoroutinesApi::class)
class PendingNoticesTest {
    private val disk = Disk()
    private val vault = InMemoryTokenVault()

    /** One run of the app over the same disk and token store. */
    private inner class Run(private val test: TestScope, me: String) {
        val scope = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext.job))
        private val clock = test.virtualTimeClock()
        val transport = FakeApiTransport().apply {
            on(Ops.ME) { FakeAnswer.Value(user(me)) }
            on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
        }
        private val sessions = SessionManager(SessionDependencies(vault, scope, clock), TokenRefresher { RefreshOutcome.Transient("not scripted") })
        private val cache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope, clock = clock, storeFactory = disk))

        init {
            CacheSessionBinding(cache, sessions, scope)
        }

        val auth = StapelAuth(AuthApiClient(transport), sessions, cache, scope, clock = clock)
        val removed get() = auth.removedCredentials.pending.value
        val released get() = auth.releasedContact.pending.value

        suspend fun start(): Run {
            auth.session.restore()
            settle()
            return this
        }

        suspend fun signIn(answer: AuthResponse) {
            auth.sessionImpl.adopt(answer)
            settle()
        }

        fun settle() {
            test.runCurrent()
            test.advanceTimeBy(5.seconds)
            test.runCurrent()
        }

        fun die() = scope.cancel()
    }

    private suspend fun TestScope.run(me: String = "u1") = Run(this, me).start()

    private fun marked(id: String) = session(id, AuthResponseStatus.LoggedIn)
        .copy(credentialsRemoved = listOf("password"), contactReleasedFromAnotherAccount = true)

    @Test
    fun unreadNoticesAreBackAfterARestart() = runTest {
        val first = run()
        first.signIn(marked("u1"))
        first.die()

        val second = run()
        assertEquals(setOf(RemovedCredential.Password), second.removed)
        assertTrue(second.released)
    }

    @Test
    fun anAcknowledgedNoticeStaysGoneAndTheOtherOneStays() = runTest {
        val first = run()
        first.signIn(marked("u1"))
        first.auth.removedCredentials.acknowledge()
        first.settle()
        first.die()

        val second = run()
        assertEquals(emptySet(), second.removed)
        assertTrue(second.released)
        second.auth.releasedContact.acknowledge()
        second.settle()
        second.die()

        val third = run()
        assertEquals(emptySet(), third.removed)
        assertFalse(third.released)
    }

    @Test
    fun anotherAccountNeverSeesIt() = runTest {
        val first = run()
        first.signIn(marked("u1"))
        first.signIn(session("u2", AuthResponseStatus.LoggedIn))
        assertEquals(emptySet(), first.removed)
        assertFalse(first.released)
        first.die()

        val second = run(me = "u2")
        assertEquals(emptySet(), second.removed)
        assertFalse(second.released)
        // Nobody signed u1 out: it is still to be told.
        second.signIn(session("u1", AuthResponseStatus.LoggedIn))
        assertEquals(setOf(RemovedCredential.Password), second.removed)
        assertTrue(second.released)
    }

    @Test
    fun signingOutForgetsIt() = runTest {
        val first = run()
        first.signIn(marked("u1"))
        first.auth.session.logout()
        first.settle()
        first.signIn(session("u1", AuthResponseStatus.LoggedIn))
        assertEquals(emptySet(), first.removed)
        first.die()

        val second = run()
        assertEquals(emptySet(), second.removed)
        assertFalse(second.released)
    }
}
