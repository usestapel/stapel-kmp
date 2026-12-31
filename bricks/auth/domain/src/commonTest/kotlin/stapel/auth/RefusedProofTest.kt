package stapel.auth

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import stapel.auth.api.AuthApiClient
import stapel.auth.api.model.AuthResponse
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.OtpSentResponse
import stapel.auth.api.model.PasskeyAuthCompleteBody
import stapel.auth.api.model.TOTPChallengeVerify
import stapel.auth.api.model.TokenPairResponse
import stapel.auth.error.AuthErrorReason
import stapel.auth.model.OtpChannel
import stapel.auth.presentation.OtpSignInIntent
import stapel.auth.presentation.OtpSignInPresenter
import stapel.auth.presentation.OtpSignInState
import stapel.auth.presentation.PasswordSignInIntent
import stapel.auth.presentation.PasswordSignInPresenter
import stapel.auth.presentation.PasswordSignInState
import stapel.auth.session.AuthTokenRefresher
import stapel.auth.session.accountId
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.mvi.PresenterContext
import stapel.network.HttpTransport
import stapel.network.NetworkDependencies
import stapel.network.SessionMode
import stapel.network.StapelTransport
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.result.StapelResult
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.SequentialIdGenerator
import stapel.testing.testEnvironment
import stapel.testing.virtualTimeClock
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** A guest who signs in slips: over the real pipeline and session, the slip reaches the server once and the guest stays. */
@OptIn(ExperimentalCoroutinesApi::class)
class RefusedProofTest {
    private class World(test: TestScope) : HttpTransport {
        private val clock = test.virtualTimeClock()
        private val arrived = mutableListOf<Pair<String, String?>>()

        /** What the server says to a proof, by the bearer it came with. */
        var verdict: (bearer: String?) -> WireOutcome = { refused(401, "error.401.invalid_credentials") }
        private val deps = NetworkDependencies(testEnvironment(), clock, SequentialIdGenerator())
        val sessions = SessionManager(
            SessionDependencies(InMemoryTokenVault(), test.backgroundScope, clock), AuthTokenRefresher(AuthApiClient(StapelTransport(deps, transport = this))),
            SessionConfig(mode = SessionMode.BearerTokens),
        )
        val api = AuthApiClient(StapelTransport(deps, authenticator = sessions.authenticator, transport = this))
        val auth = StapelAuth(
            api, sessions, StapelCache(StapelCacheConfig(json = WireJson, scope = test.backgroundScope, clock = clock)), test.backgroundScope, clock = clock,
        )
        val context = PresenterContext(test.backgroundScope)

        override suspend fun send(request: WireRequest): WireOutcome {
            val path = "/" + request.url.substringAfter("://").substringAfter('/').substringBefore('?')
            val bearer = request.header("Authorization")?.removePrefix("Bearer ")
            arrived += path to bearer
            return when {
                path.endsWith("/token/refresh/") -> json(WireJson.encodeToString(TokenPairResponse.serializer(), TokenPairResponse(refresh = "r2", access = RENEWED)))
                path.endsWith("/request/") -> json(WireJson.encodeToString(OtpSentResponse.serializer(), sent))
                path.endsWith("/verify/") || path.endsWith("/login/") || path.endsWith("/complete/") -> verdict(bearer)
                else -> refused(404, "error.404.not_found")
            }
        }

        override fun close() {}

        suspend fun guest() {
            sessions.restore()
            sessions.adopt(TokenPair(FIRST, "r1"), SessionKind.Anonymous)
        }

        fun sentTo(end: String) = arrived.filter { it.first.endsWith(end) }.map { it.second }

        fun assertOnce(end: String) {
            assertEquals(listOf<String?>(FIRST), sentTo(end), "sent once")
            assertEquals(0, sentTo("/token/refresh/").size, "no refresh")
            assertEquals("g", sessions.state.value.accountId(), "the guest's session goes on")
        }
    }

    @Test
    fun aWrongPasswordIsSentOnce() = runTest {
        val world = World(this).apply { guest() }
        val form = PasswordSignInPresenter(world.auth, world.context)
        form.dispatch(PasswordSignInIntent.SignIn("a@example.com", "wrong"))
        runCurrent()
        assertEquals(AuthErrorReason.InvalidCredentials, assertIs<PasswordSignInState.Failed>(form.state.value).error.reason)
        world.assertOnce("/password/login/")
    }

    private suspend fun TestScope.codeOf(world: World): OtpSignInPresenter {
        val form = OtpSignInPresenter(world.auth, world.context)
        form.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Phone, "+12025550100"))
        runCurrent()
        assertIs<OtpSignInState.CodeSent>(form.state.value)
        form.dispatch(OtpSignInIntent.SubmitCode("0000"))
        runCurrent()
        return form
    }

    @Test
    fun aWrongPhoneCodeIsSentOnceWhateverTheStatus() = runTest {
        for (answer in listOf(refused(400, "error.400.invalid_code"), refused(401, "error.401.something_new"), WireOutcome.Response(401, emptyList(), ByteArray(0)))) {
            val world = World(this).apply { guest() }
            world.verdict = { answer }
            assertIs<OtpSignInState.CodeSent>(codeOf(world).state.value)
            world.assertOnce("/phone/verify/")
        }
    }

    @Test
    fun aRefusedSecondFactorAndPasskeyAreSentOnce() = runTest {
        for (code in listOf("error.401.invalid_credentials", "error.401.something_new")) {
            val world = World(this).apply { guest() }
            world.verdict = { refused(401, code) }
            val totp = assertIs<StapelResult.Err<*>>(world.api.totpChallengeVerify(TOTPChallengeVerify("challenge", code = "000000")))
            assertEquals(code, totp.error.code.value)
            world.assertOnce("/totp/challenge/verify/")
            val passkey = assertIs<StapelResult.Err<*>>(world.api.passkeyAuthenticateComplete(PasskeyAuthCompleteBody("key", JsonObject(emptyMap()))))
            assertEquals(code, passkey.error.code.value)
            world.assertOnce("/passkey/authenticate/complete/")
        }
    }

    /** The server refuses the dead token before it looks at the code; the right code then signs in. */
    @Test
    fun aGuestWhoseTokenDiedSignsInWithTheSameCode() = runTest {
        val world = World(this).apply { guest() }
        world.verdict = { bearer ->
            if (bearer == RENEWED) json(WireJson.encodeToString(AuthResponse.serializer(), session("u1", AuthResponseStatus.LoggedIn))) else refused(401, "error.401.unauthorized")
        }
        assertIs<OtpSignInState.Done>(codeOf(world).state.value)
        assertEquals(listOf<String?>(FIRST, RENEWED), world.sentTo("/phone/verify/"))
        assertEquals(1, world.sentTo("/token/refresh/").size)
        assertEquals("u1", world.sessions.state.value.accountId())
    }

    private companion object {
        val FIRST = jwt("g", salt = "1")
        val RENEWED = jwt("g", salt = "2")

        fun json(body: String) = WireOutcome.Response(200, emptyList(), body.encodeToByteArray())

        fun refused(status: Int, code: String) = WireOutcome.Response(status, emptyList(), """{"localizable_error":"$code","params":{}}""".encodeToByteArray())
    }
}
