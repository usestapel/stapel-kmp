package stapel.session.di

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.config.ClientInfo
import stapel.config.ClientPlatform
import stapel.config.Posture
import stapel.config.StapelEnvironment
import stapel.di.SessionScopeHandle
import stapel.di.stapelKoin
import stapel.network.ExpectedAccount
import stapel.network.ExpectedAccountServices
import stapel.network.ExpectedAccountState
import stapel.network.ExpectedAccountSupport
import stapel.network.HttpTransport
import stapel.network.RequestAuthenticator
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.network.di.NetworkQualifiers
import stapel.network.di.networkModule
import stapel.network.di.noSessionsModule
import stapel.result.StapelResult
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.session.LogoutHook
import stapel.session.RefreshOutcome
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.wire.ApiTransport
import stapel.wire.AuthRequirement
import stapel.wire.BodyEncoding
import stapel.wire.ErrorDecoder
import stapel.wire.OperationCall
import stapel.wire.OperationKind
import stapel.wire.OperationSpec
import stapel.wire.ResponseKind
import stapel.result.ErrorEnvelope
import stapel.result.ServerRefusal
import stapel.result.StapelError
import stapel.result.TransportFailure
import stapel.wire.CallAccount
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** G-D3: the composition root resolves, and adding sessionModule() is what turns bearer auth on. */
class SessionGraphTest {
    private class Wire : HttpTransport {
        val requests = mutableListOf<WireRequest>()

        override suspend fun send(request: WireRequest): WireOutcome {
            requests += request
            return WireOutcome.Response(204, emptyList(), ByteArray(0))
        }

        override fun close() {}
    }

    private val ping = OperationSpec<Unit, Unit, StapelError>(
        "ping", "auth", "GET", "/auth/api/v1/ping/", OperationKind.Query, AuthRequirement.Optional,
        BodyEncoding.None, null, ResponseKind.Empty, mapOf(204 to null),
        object : ErrorDecoder<StapelError> {
            override fun domain(envelope: ErrorEnvelope): StapelError = ServerRefusal(envelope)

            override fun transport(failure: TransportFailure): StapelError = failure
        },
    )

    @Test
    fun graphResolvesAndTheSessionAuthenticatesTheTransport() = runBlocking {
        val wire = Wire()
        val hookCauses = mutableListOf<SessionEnd>()
        val env = StapelEnvironment.single(
            "test", "https://api.example.com/", Posture.Prototype,
            ClientInfo("com.example.app", "1", "1", ClientPlatform.Desktop, "macOS", "15", null, "0"),
        )
        val app = stapelKoin(
            modules = listOf(
                runtimeModule(PlatformContext()),
                networkModule(env),
                sessionModule(),
                module {
                    single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("not in this test") } }
                    single<LogoutHook>(stapel.di.StapelQualifiers.contribution("test")) { LogoutHook { hookCauses += it } }
                },
            ),
            overrides = listOf(
                module {
                    single<TokenVault> { InMemoryTokenVault() }
                    single<HttpTransport> { wire }
                },
            ),
            global = false,
        )
        try {
            val koin = app.koin
            val session = koin.get<SessionManager>()
            assertSame(session.authenticator, koin.get<RequestAuthenticator>())
            val api = koin.get<ApiTransport>()
            assertNotSame(api, koin.get<ApiTransport>(NetworkQualifiers.Bare))
            val scopes = koin.get<SessionScopeHandle>()

            session.restore()
            assertIs<StapelResult.Ok<Unit>>(api.execute(ping, OperationCall()))
            assertNull(wire.requests.last().header("Authorization"))

            session.adopt(TokenPair("access-1", "refresh-1"), SessionKind.Authenticated)
            api.execute(ping, OperationCall())
            assertEquals("Bearer access-1", wire.requests.last().header("Authorization"))
            koin.get<ApiTransport>(NetworkQualifiers.Bare).execute(ping, OperationCall())
            assertNull(wire.requests.last().header("Authorization"), "the bare transport never authenticates")
            koin.get<ApiTransport>(NetworkQualifiers.Bare).execute(ping, OperationCall(headers = listOf(ExpectedAccount.DEFAULT_HEADER to "x")))
            assertEquals(
                ExpectedAccountState.HostHeaderRemoved, koin.get<ExpectedAccountServices>().states.value["auth"],
                "a header taken off by the bare transport shows where the app looks",
            )

            repeat(50) { if (scopes.current.value == null) kotlinx.coroutines.delay(10) }
            assertNotNull(scopes.current.value, "a session scope opens for a live session")
            session.logout()
            assertEquals(listOf(SessionEnd.Logout), hookCauses, "contributed logout hooks are registered")
        } finally {
            app.close()
        }
    }

    private val rename = OperationSpec<Unit, Unit, StapelError>(
        "rename", "auth", "POST", "/auth/api/v1/rename/", OperationKind.Mutation, AuthRequirement.Required,
        BodyEncoding.None, null, ResponseKind.Empty, mapOf(204 to null), ping.errors,
    )

    private fun graph(wire: Wire, vararg modules: Module) = stapelKoin(
        modules = listOf(
            runtimeModule(PlatformContext()),
            networkModule(
                StapelEnvironment.single(
                    "test", "https://api.example.com/", Posture.Prototype,
                    ClientInfo("com.example.app", "1", "1", ClientPlatform.Desktop, "macOS", "15", null, "0"),
                ),
            ),
        ) + modules,
        overrides = listOf(
            module {
                single<TokenVault> { InMemoryTokenVault() }
                single<HttpTransport> { wire }
            },
        ),
        global = false,
    )

    /** An app's own answer to "does this service check it" may need the transport or the session that ask for it. */
    private fun aSupportIsAsked(support: Module) = runBlocking {
        val wire = Wire()
        val app = graph(
            wire, sessionModule(), support,
            module {
                // As the auth brick binds it: over the bare transport.
                single<TokenRefresher> { get<ApiTransport>(NetworkQualifiers.Bare).let { TokenRefresher { RefreshOutcome.Transient("not in this test") } } }
            },
        )
        try {
            val session = app.koin.get<SessionManager>()
            session.restore()
            val claims = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"user_id":"a","exp":4000000000}""".encodeToByteArray())
            session.adopt(TokenPair("h.$claims.s", "r"), SessionKind.Authenticated)
            val api = app.koin.get<ApiTransport>()
            api.execute(rename, OperationCall())
            withTimeout(10.seconds) { app.koin.get<ExpectedAccountServices>().states.first { it["auth"] == ExpectedAccountState.Active } }
            api.execute(rename, OperationCall())
            assertEquals("a", wire.requests.last().header(ExpectedAccount.DEFAULT_HEADER))
        } finally {
            app.close()
        }
    }

    @Test
    fun aHostsSupportMayAskOverTheBareTransport() = aSupportIsAsked(
        module {
            single<ExpectedAccountSupport> {
                val bare = get<ApiTransport>(NetworkQualifiers.Bare)
                ExpectedAccountSupport { _, _ -> bare.execute(ping, OperationCall()) is StapelResult.Ok }
            }
        },
    )

    @Test
    fun aHostsSupportMayNeedTheSession() = aSupportIsAsked(
        module {
            single<ExpectedAccountSupport> {
                val session = get<SessionManager>()
                ExpectedAccountSupport { _, _ -> session.state.value is SessionState.Authenticated }
            }
        },
    )

    @Test
    fun aCallMadeAsAnAccountInAnAppWithoutSessionsSaysSo() = runBlocking {
        val wire = Wire()
        val app = graph(wire, noSessionsModule())
        try {
            for (op in listOf(ping, rename)) {
                val made = withContext(CallAccount("a")) { app.koin.get<ApiTransport>().execute(op, OperationCall()) }
                assertIs<TransportFailure.Unexpected>((made as StapelResult.Err).error)
            }
            assertTrue(wire.requests.isEmpty())
        } finally {
            app.close()
        }
    }
}
