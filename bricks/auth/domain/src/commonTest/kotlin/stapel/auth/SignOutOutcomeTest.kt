@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.auth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.auth.api.AuthApiClient
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.LogoutRequest
import stapel.auth.api.model.LogoutResponse
import stapel.auth.session.AuthState
import stapel.auth.session.AuthTokenRefresher
import stapel.auth.session.LogoutResult
import stapel.auth.session.SignOutReason
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.network.ExpectedAccount
import stapel.network.NetworkConfig
import stapel.network.NetworkDependencies
import stapel.network.SessionMode
import stapel.network.StapelTransport
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.TransportFailure
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.NetworkStatus
import stapel.session.Erasure
import stapel.session.RevokeOutcome
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionManager
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.FakeConnectivity
import stapel.testing.FakeTransport
import stapel.testing.SequentialIdGenerator
import stapel.testing.testEnvironment
import stapel.testing.virtualTimeClock
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val SESSIONS_DELETE = "auth_api_v1_sessions_destroy"

/** What a sign-out answers when the device or the server did not follow, over the real refresher. */
class SignOutOutcomeTest {
    private class Marks(val fails: Boolean) : DeviceOnlyStore {
        private var text: String? = null

        override suspend fun read(key: String): String? = text

        override suspend fun write(key: String, value: String?) {
            check(!fails) { "the disk is full" }
            text = value
        }
    }

    private class StuckVault(private val inner: TokenVault = InMemoryTokenVault()) : TokenVault by inner {
        override suspend fun clear(): Unit = error("the vault is busy")
    }

    private class App(scope: TestScope, vault: TokenVault, marks: DeviceOnlyStore) {
        val transport = FakeApiTransport()
        val api = AuthApiClient(transport)
        val network = FakeConnectivity()
        private val clock = scope.virtualTimeClock()
        val sessions = SessionManager(
            SessionDependencies(vault, scope.backgroundScope, clock, network, signOutMarks = marks),
            AuthTokenRefresher(api), SessionConfig(mode = SessionMode.BearerTokens),
        )
        val auth = StapelAuth(
            api, sessions,
            StapelCache(StapelCacheConfig(json = WireJson, scope = scope.backgroundScope, clock = clock)), scope.backgroundScope, clock = clock,
        )

        fun logout(up: Boolean) = transport.on(Ops.LOGOUT) {
            if (up) FakeAnswer.Value(LogoutResponse("ok")) else FakeAnswer.Failure(TransportFailure.Offline("down"))
        }

        val sent: List<Any?> get() = transport.calls.filter { it.first == Ops.LOGOUT }.map { it.second.body }
    }

    @Test
    fun aSignInThatStaysOnTheDeviceIsNotASuccessfulSignOut() = runTest {
        for (online in listOf(true, false)) for (markFails in listOf(false, true)) {
            val vault = StuckVault()
            val marks = Marks(markFails)
            val app = App(this, vault, marks)
            app.logout(online)
            app.auth.session.restore()
            app.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
            assertEquals(if (markFails) LogoutResult.MayReturn else LogoutResult.NotErased, app.auth.session.logout())
            runCurrent()
            val left = if (markFails) Erasure.Failed else Erasure.Pending
            assertEquals<AuthState>(AuthState.SignedOut(SignOutReason.UserRequested, left), app.auth.session.state.value)

            val next = App(this, vault, marks).apply { transport.on(Ops.ME) { FakeAnswer.Value(user("u1")) } }
            next.auth.session.restore()
            runCurrent()
            assertEquals(markFails, next.auth.session.state.value is AuthState.SignedIn, "online=$online: only what the outcome warned of")
        }
    }

    @Test
    fun theServersSignOutIsRepeatedWithTheEndedPairAloneOnceTheNetworkIsBack() = runTest {
        val app = App(this, InMemoryTokenVault(), Marks(false))
        app.auth.session.restore()
        app.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        app.network.set(NetworkStatus.Offline)
        app.logout(up = false)
        assertEquals(LogoutResult.LocalOnly, app.auth.session.logout())
        advanceTimeBy(10.minutes)
        assertEquals(1, app.sent.size)
        app.logout(up = true)
        app.network.set(NetworkStatus.Online())
        advanceTimeBy(1.seconds)
        assertEquals(listOf<Any?>(LogoutRequest("r-u1-"), LogoutRequest("r-u1-")), app.sent)
        advanceTimeBy(10.minutes)
        assertEquals(2, app.sent.size)
    }

    /** A server that is down for a moment has not refused: the sign-out is made when it is back. */
    @Test
    fun aSignOutAnswered503IsMadeLater() = runTest {
        val app = App(this, InMemoryTokenVault(), Marks(false))
        app.auth.session.restore()
        app.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        app.transport.on(Ops.LOGOUT) { refusal("error.503.unavailable", 503) }
        assertEquals(LogoutResult.LocalOnly, app.auth.session.logout())
        advanceTimeBy(3.seconds)
        assertEquals(2, app.sent.size)
        app.logout(up = true)
        advanceTimeBy(10.minutes)
        assertEquals(3, app.sent.size)
    }

    /** Refused for the moment or cut off: the app started anew is nobody's, whether or not the device could delete the sign-in. */
    @Test
    fun aSignOutWithoutTheServersAnswerHoldsAfterARestart() = runTest {
        for (answer in listOf(refusal("error.503.unavailable", 503), FakeAnswer.Failure(TransportFailure.ConnectionFailed("cut off")))) {
            for (vault in listOf(InMemoryTokenVault(), StuckVault())) {
                val case = "$answer ${vault::class.simpleName}"
                val marks = Marks(false)
                val app = App(this, vault, marks)
                app.transport.on(Ops.LOGOUT) { answer }
                app.auth.session.restore()
                app.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
                assertEquals(if (vault is StuckVault) LogoutResult.NotErased else LogoutResult.LocalOnly, app.auth.session.logout(), case)
                repeat(2) {
                    val next = App(this, vault, marks).apply { transport.on(Ops.ME) { FakeAnswer.Value(user("u1")) } }
                    next.transport.on(Ops.LOGOUT) { answer }
                    next.auth.session.restore()
                    advanceTimeBy(1.minutes)
                    assertIs<AuthState.SignedOut>(next.auth.session.state.value, case)
                }
            }
        }
    }

    /** The screen with the button is left on the way: the sign-out is finished all the same, on the server too. */
    @Test
    fun aSignOutIsFinishedWhenWhoeverAskedForItIsGone() = runTest {
        val ways = mapOf<String, suspend (App) -> Unit>(
            "signOut" to { it.auth.signOut() },
            "signOut everywhere" to { it.auth.signOut(everywhere = true) },
            "logout" to { it.auth.session.logout() },
            "logoutEverywhere" to { it.auth.session.logoutEverywhere() },
        )
        for ((way, signOut) in ways) {
            val app = App(this, InMemoryTokenVault(), Marks(false))
            app.logout(up = true)
            app.transport.on(SESSIONS_DELETE) { FakeAnswer.Failure(TransportFailure.Offline("down")) }
            app.auth.session.restore()
            app.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
            val gate = CompletableDeferred<Unit>()
            app.sessions.registerFarewellHook { gate.await() }
            val screen = launch { signOut(app) }
            runCurrent()
            screen.cancel()
            screen.join()
            gate.complete(Unit)
            runCurrent()
            assertIs<AuthState.SignedOut>(app.auth.session.state.value, way)
            assertEquals(listOf<Any?>(LogoutRequest("r-u1-")), app.sent, way)
        }
    }

    /** The wait the server asked for goes along with the answer. */
    @Test
    fun aRateLimitedSignOutIsNotRepeatedBeforeTheServersTime() = runTest {
        val app = App(this, InMemoryTokenVault(), Marks(false))
        app.auth.session.restore()
        app.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        val envelope = ErrorEnvelope(ErrorCode("error.429.rate_limited"), 429, ErrorParams.Empty)
        app.transport.on(Ops.LOGOUT) { FakeAnswer.Failure(TransportFailure.RateLimited(10.minutes, envelope)) }
        assertEquals(LogoutResult.LocalOnly, app.auth.session.logout())
        advanceTimeBy(3.seconds)
        assertEquals(2, app.sent.size, "the first repeat learns the wait")
        app.logout(up = true)
        advanceTimeBy(9.minutes)
        assertEquals(2, app.sent.size)
        advanceTimeBy(2.minutes)
        assertEquals(3, app.sent.size)
    }

    @Test
    fun theAnswerToARepeatedSignOutIsClassified() = runTest {
        val transport = FakeApiTransport()
        val refresher = AuthTokenRefresher(AuthApiClient(transport))
        transport.on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
        assertEquals(RevokeOutcome.Revoked, refresher.revoke(null, null))
        for ((status, outcome) in listOf(400 to RevokeOutcome.Refused, 403 to RevokeOutcome.Refused) + listOf(408, 429, 500, 503).map { it to RevokeOutcome.NoAnswer() }) {
            transport.on(Ops.LOGOUT) { refusal("error.$status.x", status) }
            for (ended in listOf(null, TokenPair("a", "r"))) assertEquals(outcome, refresher.revoke(ended, null), "$status")
            val envelope = ErrorEnvelope(ErrorCode("error.$status.x"), status, ErrorParams.Empty)
            transport.on(Ops.LOGOUT) { FakeAnswer.Failure(TransportFailure.HttpStatus(envelope)) }
            assertEquals(outcome, refresher.revoke(null, null), "$status from the transport")
        }
        val other = ErrorEnvelope(ErrorCode("error.409.account_mismatch"), 409, ErrorParams.Empty)
        transport.on(Ops.LOGOUT) { FakeAnswer.Failure(TransportFailure.Unauthenticated(other)) }
        assertEquals(RevokeOutcome.OtherAccount, refresher.revoke(null, "a"))
        transport.on(Ops.LOGOUT) { refusal("error.409.busy", 409) }
        assertEquals(RevokeOutcome.Refused, refresher.revoke(null, "a"))
        transport.on(Ops.LOGOUT) { FakeAnswer.Failure(TransportFailure.Offline("down")) }
        assertEquals(RevokeOutcome.NoAnswer(), refresher.revoke(null, null))
    }

    /** The cookies' sign-out says whose they are; one with a refresh token in the body is nobody's by its cookies and must not. */
    @Test
    fun aRepeatedSignOutNamesTheAccountOfTheCookiesOnly() = runTest {
        val wire = FakeTransport()
        val config = NetworkConfig(expectedAccount = ExpectedAccount(services = mapOf("auth" to true)))
        val refresher = AuthTokenRefresher(AuthApiClient(StapelTransport(NetworkDependencies(testEnvironment(), virtualTimeClock(), SequentialIdGenerator()), config, transport = wire)))
        repeat(3) { wire.enqueue(200, """{"message":"ok"}""") }
        refresher.revoke(null, "a")
        refresher.revoke(null, null)
        refresher.revoke(TokenPair("a", "r"), "a")
        assertEquals(listOf("a", null, null), wire.requests.map { it.header(ExpectedAccount.DEFAULT_HEADER) })
    }
}
