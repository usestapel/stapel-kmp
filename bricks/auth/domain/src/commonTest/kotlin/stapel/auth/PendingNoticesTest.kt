package stapel.auth

import kotlin.test.assertIs
import stapel.wire.OperationSpec
import stapel.wire.OperationCall
import stapel.wire.CallAccount
import stapel.wire.ApiTransport
import stapel.session.SessionConfig
import stapel.result.StapelResult
import stapel.result.StapelError
import stapel.network.SessionMode
import stapel.mvi.PresenterContext
import stapel.auth.session.AuthTokenRefresher
import stapel.auth.session.AuthState
import stapel.auth.presentation.SetPasswordState
import stapel.auth.presentation.SetPasswordPresenter
import stapel.auth.presentation.SetPasswordIntent
import stapel.auth.model.OtpChannel
import stapel.auth.api.model.PasswordMethodsResponse
import stapel.auth.api.model.PasswordMethodMethod
import stapel.auth.api.model.PasswordMethod
import stapel.auth.api.model.PasswordChangedResponseStatus
import stapel.auth.api.model.PasswordChangedResponse
import stapel.auth.api.model.TokenPairResponse
import stapel.auth.api.model.JWTStatusTokens
import stapel.auth.api.model.JWTStatus
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CompletableDeferred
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

private const val VERIFY = "auth_api_v1_password_change_otp_verify_create"

/** The notices of a sign-in across restarts and accounts. */
@OptIn(ExperimentalCoroutinesApi::class)
class PendingNoticesTest {
    private val disk = Disk()
    private val vault = InMemoryTokenVault()

    /** The fake transport, holding the answer of [held] until [release], and noting whom it was asked for. */
    private class Held(private val inner: FakeApiTransport, private val held: String) : ApiTransport by inner {
        val release = CompletableDeferred<Unit>()
        val askedFor = mutableListOf<String?>()

        override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
            if (spec.id.startsWith("auth_api_v1_password_")) askedFor += currentCoroutineContext()[CallAccount]?.id
            if (spec.id == held) release.await()
            return inner.execute(spec, call)
        }
    }

    /** One run of the app over the same disk and token store. */
    private inner class Run(private val test: TestScope, me: String, cookies: Boolean = false) {
        val scope = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext.job))
        private val clock = test.virtualTimeClock()
        val transport = FakeApiTransport().apply {
            on(Ops.ME) { FakeAnswer.Value(user(me)) }
            on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
        }
        val wire = Held(transport, VERIFY)
        private val api = AuthApiClient(wire)
        val sessions = SessionManager(
            SessionDependencies(vault, scope, clock),
            if (cookies) AuthTokenRefresher(api) else TokenRefresher { RefreshOutcome.Transient("not scripted") },
            SessionConfig(mode = if (cookies) SessionMode.HttpOnlyCookies else SessionMode.BearerTokens),
        )
        private val cache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope, clock = clock, storeFactory = disk))

        init {
            CacheSessionBinding(cache, sessions, scope)
        }

        val auth = StapelAuth(api, sessions, cache, scope, clock = clock)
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

        /** The browser's cookies are [id]'s from now on. */
        fun cookiesOf(id: String) {
            transport.on("jwt_status") {
                FakeAnswer.Value(
                    JWTStatus(
                        authenticated = true,
                        profile = JsonObject(mapOf("id" to JsonPrimitive(id))),
                        tokens = JWTStatusTokens(true, false, 1_900_000_000, null),
                    ),
                )
            }
            transport.on(Ops.REFRESH) { FakeAnswer.Value(TokenPairResponse(refresh = "r-$id", access = jwt(id))) }
            transport.on(Ops.ME) { FakeAnswer.Value(user(id)) }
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

    /** Another account takes over by the cookies: nobody signs in here. */
    @Test
    fun anotherAccountInTheCookiesSeesNothingAndTheFirstIsToldOnItsReturn() = runTest {
        val app = Run(this, "u1", cookies = true)
        app.cookiesOf("u1")
        app.start()
        app.signIn(marked("u1"))
        assertEquals(setOf(RemovedCredential.Password), app.removed)

        app.cookiesOf("u2")
        app.auth.session.recheck()
        app.settle()
        assertEquals("u2", assertIs<AuthState.SignedIn>(app.auth.session.state.value).accountId)
        assertEquals(emptySet(), app.removed)
        assertFalse(app.released)

        app.cookiesOf("u1")
        app.auth.session.recheck()
        app.settle()
        assertEquals(setOf(RemovedCredential.Password), app.removed)
        assertTrue(app.released)
    }

    @Test
    fun aPasswordSetAsOneAccountLeavesTheNoticeOfTheNextAlone() = runTest {
        val first = run()
        first.signIn(session("u1", AuthResponseStatus.LoggedIn))
        first.transport.on("auth_api_v1_password_methods_retrieve") {
            FakeAnswer.Value(PasswordMethodsResponse(listOf(PasswordMethod(PasswordMethodMethod.Email, "a***@example.com")), hasPassword = false))
        }
        first.transport.on("auth_api_v1_password_change_otp_request_create") { FakeAnswer.Value(sent) }
        first.transport.on(VERIFY) { FakeAnswer.Value(PasswordChangedResponse(PasswordChangedResponseStatus.PasswordChanged)) }
        first.transport.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities()) }
        val presenter = SetPasswordPresenter(first.auth, PresenterContext(first.scope))
        presenter.dispatch(SetPasswordIntent.Start)
        first.settle()
        presenter.dispatch(SetPasswordIntent.SendCode(OtpChannel.Email))
        first.settle()
        presenter.dispatch(SetPasswordIntent.Submit("1111", "correct horse"))
        first.settle()

        first.signIn(marked("u2"))
        first.wire.release.complete(Unit)
        first.settle()
        assertEquals(listOf<String?>("u1", "u1", "u1"), first.wire.askedFor)
        assertEquals<SetPasswordState>(SetPasswordState.Loading, presenter.state.value)
        assertEquals(setOf(RemovedCredential.Password), first.removed)
        first.die()

        val second = run(me = "u2")
        assertEquals(setOf(RemovedCredential.Password), second.removed)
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
