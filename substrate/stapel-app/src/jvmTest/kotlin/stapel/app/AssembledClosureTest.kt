package stapel.app

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.koin.dsl.module
import stapel.app.di.StapelApp
import stapel.app.di.stapelApp
import stapel.auth.AuthConfig
import stapel.auth.StapelAuth
import stapel.auth.api.AuthApi
import stapel.auth.ui.di.AuthBrick
import stapel.cache.CacheEvent
import stapel.cache.CacheObserver
import stapel.cache.WipeTarget
import stapel.gdpr.AccountClosure
import stapel.gdpr.ClosingState
import stapel.gdpr.SignInClosure
import stapel.gdpr.api.GdprApi
import stapel.gdpr.di.GdprQualifiers
import stapel.gdpr.ui.di.GdprBrick
import stapel.navigation.NavAuthState
import stapel.network.HttpTransport
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.runtime.PlatformContext
import stapel.session.SessionEnd
import stapel.session.SessionEvent
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SignInIdentifier
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.testEnvironment
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Closing an account on the assembled graph: the real sign-in library says what the account signs in with, the real
 * session manager ends the session. The [Server] refuses the account everywhere from the moment it closes.
 */
class AssembledClosureTest {
    private class Server : HttpTransport {
        @Volatile var disabled = false
        val requests = java.util.concurrent.CopyOnWriteArrayList<WireRequest>()

        fun count(path: String) = requests.count { it.path() == path }

        fun WireRequest.path() = "/" + url.substringAfter("://").substringAfter('/').substringBefore('?')

        override suspend fun send(request: WireRequest): WireOutcome {
            requests += request
            return when (val path = request.path()) {
                CANCEL -> if (request.header("X-Closure-Token") == "secret") json(200, closure("cancelled")).also { disabled = false } else refusal(401, "error.401.gdpr.closure_token_invalid")
                STATUS -> if (request.header("X-Closure-Token") == "secret") json(200, closure("grace")) else refusal(401, "error.401.account_disabled")
                else -> when {
                    disabled -> refusal(401, "error.401.account_disabled")
                    path == CLOSE -> json(202, closure("grace", ""","closure_token":"secret"""")).also { disabled = true }
                    path == ME -> json(200, ME_ANNA)
                    path == ERASURES -> json(200, "[]")
                    else -> refusal(404, "error.404.not_found")
                }
            }
        }

        override fun close() {}
    }

    private val wipes = java.util.concurrent.CopyOnWriteArrayList<CacheEvent>()

    private var signOutQuestions = 0

    private fun app(server: Server): StapelApp = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        // Asked before a sign-out the person asks for; closing the account was confirmed already.
        bricks(AuthBrick(config = AuthConfig(confirmSignOut = { signOutQuestions++; false })), GdprBrick())
        overrides(module {
            single<HttpTransport> { server }
            single<CacheObserver> { CacheObserver { if ((it as? CacheEvent.Wiped)?.target is WipeTarget.Account) wipes += it } }
            single<TokenVault> { InMemoryTokenVault() }
            single<TokenVault>(GdprQualifiers.ClosureVault) { InMemoryTokenVault() }
        })
        global(false)
    }

    @Test
    fun closingSignsOutOnceWipesOnceAndTheRefusedSignInOffersToCancel() = runBlocking {
        withTimeout(30.seconds) {
            val server = Server()
            app(server).use { app ->
                val sessions = app.koin.get<SessionManager>()
                val closure = app.koin.get<AccountClosure>()
                val ends = java.util.concurrent.CopyOnWriteArrayList<SessionEnd>()
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) { sessions.events.collect { if (it is SessionEvent.Ended) ends += it.cause } }
                var farewells = 0
                var hooks = 0
                // As the push library does: a call of the leaving account while the sign-out runs.
                sessions.registerFarewellHook {
                    farewells++
                    app.koin.get<GdprApi>().listMeErasures()
                }
                sessions.registerLogoutHook { hooks++ }
                sessions.restore()
                sessions.adopt(TokenPair("h.$ANNA.s", "refresh"), SessionKind.Authenticated)
                app.navAuth.authState().first { it == NavAuthState.Member }

                assertTrue(closure.close(checkNotNull(closure.request())))
                app.navAuth.authState().first { it == NavAuthState.Anonymous }
                assertIs<ClosingState.Requested>(closure.closing.first { it is ClosingState.Requested })
                app.koin.get<GdprApi>().listMeErasures()
                delay(200)
                assertEquals(listOf<SessionEnd>(SessionEnd.Logout), ends.toList())
                assertEquals(1 to 1, farewells to hooks)
                assertEquals(0, signOutQuestions, "asked about the sign-out after the closing was confirmed")
                assertEquals(1, wipes.size, "$wipes")
                assertEquals(1, server.count(CLOSE))
                assertTrue(server.count(REFRESH) <= 1, "refreshing went on: ${server.count(REFRESH)}")
                assertNull(sessions.currentTokens())

                closure.dismissOnSignIn()
                closure.signInRefused(SignInIdentifier(SignInIdentifier.Kind.Email, "anna@example.com"))
                val date = Instant.parse("2027-03-08T00:00:00Z")
                assertEquals(SignInClosure.Pending(date, canCancel = true), closure.onSignIn.first { it is SignInClosure.Pending })
                closure.cancel()
                closure.onSignIn.first { it == SignInClosure.Cancelled }
                assertEquals(1, server.count(CANCEL))
                watcher.cancel()
            }
        }
    }

    /** Nothing of the closure is there, and nothing is asked, unless the app installs the brick. */
    @Test
    fun anAppWithoutTheBrickHasNoClosure() {
        stapelApp(PlatformContext()) {
            environment(testEnvironment())
            bricks(AuthBrick())
            overrides(module { single<TokenVault> { InMemoryTokenVault() } })
            global(false)
        }.use { app ->
            assertNull(app.koin.getOrNull<AccountClosure>())
            assertNull(app.koin.getOrNull<stapel.app.di.DisabledAccountPanel>())
            assertTrue(app.koin.getOrNull<AuthApi>() != null && app.koin.getOrNull<StapelAuth>() != null)
        }
    }

    private companion object {
        const val CLOSE = "/gdpr/api/v1/user/account/close"
        const val STATUS = "/gdpr/api/v1/user/account/close/status"
        const val CANCEL = "/gdpr/api/v1/user/account/cancel-close"
        const val ERASURES = "/gdpr/api/v1/me/erasures"
        const val ME = "/auth/api/v1/me/"
        const val REFRESH = "/auth/api/v1/token/refresh/"
        val ANNA = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"user_id":"anna"}""".encodeToByteArray())
        const val ME_ANNA = """{"id":"anna","username":"anna-1","email":"anna@example.com","auth_type":"email","is_email_verified":true,"is_phone_verified":false,
            "is_anonymous":false,"is_staff":false,"is_superuser":false,"oauth_provider":null,"created_at":"2026-01-01T00:00:00Z","last_login":null,"contacts_to_confirm":[]}"""

        fun closure(status: String, more: String = "") =
            """{"status":"$status","initiated_at":"2027-02-06T00:00:00Z","grace_ends_at":"2027-03-08T00:00:00Z","can_cancel":true$more}"""

        fun json(status: Int, body: String) = WireOutcome.Response(status, listOf("Content-Type" to "application/json"), body.encodeToByteArray())

        fun refusal(status: Int, code: String) = json(status, """{"localizable_error":"$code","error":"x","params":{}}""")
    }
}
