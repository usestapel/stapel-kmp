package stapel.auth

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.auth.api.AuthApiClient
import stapel.auth.api.model.AuthResponse
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.JWTStatus
import stapel.auth.api.model.JWTStatusTokens
import stapel.auth.api.model.OtpSentResponse
import stapel.auth.api.model.TokenPairResponse
import stapel.auth.api.model.User
import stapel.auth.di.signedInOver
import stapel.auth.error.AuthErrorReason
import stapel.auth.model.OtpChannel
import stapel.auth.presentation.OtpSignInIntent
import stapel.auth.presentation.OtpSignInPresenter
import stapel.auth.presentation.OtpSignInState
import stapel.auth.session.AuthTokenRefresher
import stapel.auth.session.accountId
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.mvi.PresenterContext
import stapel.network.ExpectedAccount
import stapel.network.HttpTransport
import stapel.network.NetworkConfig
import stapel.network.NetworkDependencies
import stapel.network.SessionMode
import stapel.network.StapelTransport
import stapel.network.WireOutcome
import stapel.network.WireRequest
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

/** Whose contact a proof is, over the real pipeline and session, with a server that compares the account a request names. */
@OptIn(ExperimentalCoroutinesApi::class)
class ProofOfItsAccountTest {
    private class Arrived(val path: String, val user: String?, val named: String?)

    private class World(val test: TestScope, val cookies: Boolean) : HttpTransport {
        val clock = test.virtualTimeClock()

        /** Whose the browser's cookies are. */
        var jar: String? = null
        val arrived = mutableListOf<Arrived>()

        /** What the server says to a code request. */
        var requested: WireOutcome = json(OtpSentResponse.serializer(), sent)
        private val deps = NetworkDependencies(testEnvironment(), clock, SequentialIdGenerator())
        private val bare = StapelTransport(deps, transport = this)
        val sessions = SessionManager(
            SessionDependencies(InMemoryTokenVault(), test.backgroundScope, clock), AuthTokenRefresher(AuthApiClient(bare)),
            SessionConfig(mode = if (cookies) SessionMode.HttpOnlyCookies else SessionMode.BearerTokens),
        )
        private val config = NetworkConfig(expectedAccount = ExpectedAccount(services = mapOf("auth" to true)))
        val auth = StapelAuth(
            AuthApiClient(StapelTransport(deps, config, authenticator = sessions.authenticator, transport = this)), sessions,
            StapelCache(StapelCacheConfig(json = WireJson, scope = test.backgroundScope, clock = clock)), test.backgroundScope, clock = clock,
        ).also { it.sessionImpl.whoseCookies = signedInOver(bare) }
        val form = OtpSignInPresenter(auth, PresenterContext(test.backgroundScope))
        val account: String? get() = sessions.state.value.accountId()

        override suspend fun send(request: WireRequest): WireOutcome {
            val path = "/" + request.url.substringAfter("://").substringAfter('/').substringBefore('?')
            val user = if (cookies) jar else ids[request.header("Authorization")]
            val named = request.header(ExpectedAccount.DEFAULT_HEADER)
            arrived += Arrived(path, user, named)
            return when {
                named != null && named != user -> refused(409, ExpectedAccount.DEFAULT_MISMATCH_CODE)
                path.endsWith("/request/") -> requested
                path.endsWith("/verify/") -> json(AuthResponse.serializer(), session(user ?: "new", AuthResponseStatus.Modified))
                user == null -> refused(401, "error.401.refresh_not_provided")
                path == "/auth/api/v1/me/" -> json(User.serializer(), user(user))
                path == "/auth/api/v1/token/refresh/" -> json(TokenPairResponse.serializer(), TokenPairResponse(refresh = "r-$user", access = jwt(user)))
                path == "/auth/api/v1/jwt/status/" -> json(
                    JWTStatus.serializer(),
                    JWTStatus(authenticated = true, profile = JsonObject(mapOf("id" to JsonPrimitive(user))), tokens = JWTStatusTokens(true, false, 1_900_000_000, null)),
                )
                else -> refused(404, "error.404.not_found")
            }
        }

        private val ids = mutableMapOf<String?, String>()

        override fun close() {}

        suspend fun signIn(user: String, kind: SessionKind = SessionKind.Authenticated) {
            if (cookies) jar = user
            ids["Bearer " + jwt(user)] = user
            sessions.adopt(TokenPair(jwt(user), "r-$user"), kind)
            test.runCurrent()
            assertEquals(user, account)
        }

        suspend fun proof(channel: OtpChannel) {
            form.dispatch(OtpSignInIntent.RequestCode(channel, "c", proveForCurrentAccount = true))
            test.runCurrent()
            assertIs<OtpSignInState.CodeSent>(form.state.value)
        }

        suspend fun code() {
            form.dispatch(OtpSignInIntent.SubmitCode("0000"))
            test.runCurrent()
        }

        fun sentTo(end: String) = arrived.filter { it.path.endsWith(end) }
    }

    @Test
    fun aProofNamesTheAccountItIsFor() = runTest {
        for (channel in listOf(OtpChannel.Email, OtpChannel.Phone)) for (cookies in listOf(true, false)) {
            val world = World(this, cookies)
            world.sessions.restore()
            world.signIn("a")
            world.proof(channel)
            world.code()
            assertEquals(listOf<String?>("a"), world.sentTo("/request/").map { it.named }, "$channel cookies=$cookies")
            assertEquals(listOf<String?>("a"), world.sentTo("/verify/").map { it.named }, "$channel cookies=$cookies")
            assertIs<OtpSignInState.Done>(world.form.state.value)
        }
    }

    /** Another tab signed in as b between the two steps, and this one has not looked yet: the server is told whose the code is. */
    @Test
    fun aCodeSubmittedWithAnotherPersonsCookiesProvesNothingForThem() = runTest {
        for (channel in listOf(OtpChannel.Email, OtpChannel.Phone)) {
            val world = World(this, cookies = true)
            world.sessions.restore()
            world.signIn("a")
            world.proof(channel)
            world.jar = "b"
            world.code()
            assertEquals(listOf<String?>("a"), world.sentTo("/verify/").map { it.named }, "$channel: named, and sent once")
            assertEquals(AuthErrorReason.Unauthenticated, assertIs<OtpSignInState.CodeSent>(world.form.state.value).error?.reason)
            assertEquals("b", world.account, "the session follows the cookies")
        }
    }

    /** b is signed in here by the time the code of a's proof is typed in. */
    @Test
    fun aCodeSubmittedInTheNextSessionIsNotSent() = runTest {
        for (channel in listOf(OtpChannel.Email, OtpChannel.Phone)) for (cookies in listOf(true, false)) {
            val world = World(this, cookies)
            world.sessions.restore()
            world.signIn("a")
            world.proof(channel)
            world.signIn("b")
            world.code()
            assertEquals(0, world.sentTo("/verify/").size, "$channel cookies=$cookies")
        }
    }

    @Test
    fun aSignInNamesNobody() = runTest {
        val world = World(this, cookies = true)
        world.sessions.restore()
        world.signIn("g", SessionKind.Anonymous)
        world.form.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Email, "c"))
        runCurrent()
        world.code()
        assertEquals(listOf<String?>(null, null), (world.sentTo("/request/") + world.sentTo("/verify/")).map { it.named })
    }

    /** "You are already signed in as b" is shown, and only that: the guest's session stays until the person chooses. */
    @Test
    fun whoIsSignedInIsShownWithoutChangingTheSession() = runTest {
        val world = World(this, cookies = true)
        world.sessions.restore()
        world.signIn("g", SessionKind.Anonymous)
        world.jar = "b"
        world.requested = refused(409, "error.409.already_signed_in")
        world.arrived.clear()
        world.form.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Email, "c"))
        runCurrent()
        assertEquals("b", assertIs<OtpSignInState.AlreadySignedIn>(world.form.state.value).user?.id)
        assertEquals(listOf<String?>(null), world.sentTo("/me/").map { it.named })
        assertEquals("g", world.account)
    }

    private companion object {
        fun <T> json(serializer: KSerializer<T>, value: T) = WireOutcome.Response(200, emptyList(), WireJson.encodeToString(serializer, value).encodeToByteArray())

        fun refused(status: Int, code: String) = WireOutcome.Response(status, emptyList(), """{"localizable_error":"$code","params":{}}""".encodeToByteArray())
    }
}
