package stapel.session

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.config.ClientInfo
import stapel.config.ClientPlatform
import stapel.config.Posture
import stapel.config.StapelEnvironment
import stapel.di.stapelKoin
import stapel.network.RefreshVerdict
import stapel.network.SessionMode
import stapel.network.di.networkModule
import stapel.runtime.LogLevel
import stapel.runtime.PlatformContext
import stapel.runtime.StapelLogger
import stapel.runtime.defaultDispatchers
import stapel.runtime.di.runtimeModule
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import stapel.session.vault.platformTokenVault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Rule 17: a page gets a bearer session only when the host named the mode and brought a vault that keeps the pair. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BrowserBearerTest {
    private class Page(scope: TestScope, vault: TokenVault) {
        val errors = mutableListOf<String>()
        val journal = mutableListOf<String>()
        val events = mutableListOf<SessionEvent>()
        val refresher = ScriptedRefresher { RefreshOutcome.Rotated(pair("A2")) }
        val manager = SessionManager(
            SessionDependencies(
                vault, scope.backgroundScope, FakeClock(),
                logger = object : StapelLogger {
                    override fun isEnabled(level: LogLevel, tag: String) = level == LogLevel.Error

                    override fun log(level: LogLevel, tag: String, message: String, error: Throwable?, fields: Map<String, String>) {
                        if (level == LogLevel.Error) errors += message
                    }
                },
            ),
            refresher,
            Bearer,
        )

        init {
            manager.registerLogoutHook { journal += "end $it" }
            manager.registerStartHook { journal += "start $it" }
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { manager.events.toList(events) }
        }

        suspend fun assertNobody() {
            assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.StorageLost), manager.state.value)
            assertNull(manager.accessToken())
            assertNull(manager.currentTokens())
            assertNull(manager.authenticator.credential())
            assertEquals(RefreshVerdict.NoSession, manager.refresh(null))
            assertEquals(1, errors.size, "$errors")
            assertNamesBothChoices(errors.single())
        }
    }

    @Test
    fun theFactoryWithoutAModeFailsNamingBothChoices() = runTest {
        val e = assertFailsWith<IllegalArgumentException> {
            SessionManager(SessionDependencies(InMemoryTokenVault(), backgroundScope, FakeClock()), ScriptedRefresher { RefreshOutcome.Transient() })
        }
        assertNamesBothChoices(e.message.orEmpty())
    }

    private fun modeOf(vararg modules: Module): SessionMode {
        val app = stapelKoin(
            modules = listOf(runtimeModule(PlatformContext())) + modules +
                module { single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("not in this test") } } },
            global = false,
        )
        try {
            return app.koin.get<SessionManager>().mode.also { assertEquals(it, app.koin.get<SessionMode>()) }
        } finally {
            app.close()
        }
    }

    @Test
    fun aGraphWithoutAnEnvironmentLivesOnCookies() {
        assertEquals(SessionMode.HttpOnlyCookies, modeOf(sessionModule()))
        assertEquals(SessionMode.BearerTokens, modeOf(sessionModule(Bearer)), "named by the host")
    }

    @Test
    fun aHandBuiltClientInfoDoesNotTakeThePageOutOfItsCookies() {
        for (platform in ClientPlatform.entries) {
            val env = StapelEnvironment.single(
                "test", "https://api.example.com/", Posture.Prototype,
                ClientInfo("com.example.app", "1", "1", platform, platform.hintName, "1", null, "0"),
            )
            assertEquals(SessionMode.HttpOnlyCookies, modeOf(networkModule(env), sessionModule()), "$platform")
        }
    }

    @Test
    fun aNamedBearerModeWithAVaultOfTheHostWorks() = runTest {
        val vault = InMemoryTokenVault()
        val page = Page(this, vault)
        page.manager.restore()
        page.manager.adopt(pair("A"), SessionKind.Authenticated)
        assertEquals("access-A", page.manager.accessToken())
        assertEquals("refresh-A", assertIs<VaultRead.Present>(vault.read()).session.tokens.refreshToken)
        assertEquals("access-A2", assertIs<RefreshVerdict.Refreshed>(page.manager.refresh("access-A")).accessToken)
        assertEquals("refresh-A2", assertIs<VaultRead.Present>(vault.read()).session.tokens.refreshToken)
        page.manager.logout()
        assertEquals<SessionState>(SessionState.Unauthenticated(SessionEnd.Logout), page.manager.state.value)
        assertNull(page.manager.accessToken())
        assertIs<VaultRead.Empty>(vault.read())
        assertTrue(page.errors.isEmpty(), "${page.errors}")
    }

    @Test
    fun thePlatformsVaultFailsTheSignInAndKeepsNothing() = runTest {
        val page = Page(this, platformTokenVault(PlatformContext(), defaultDispatchers()))
        page.manager.restore()
        page.manager.adopt(pair("A"), SessionKind.Authenticated)
        page.assertNobody()
        assertEquals(emptyList(), page.journal, "a hook told of the account would wait for a session that never comes")
        assertTrue(page.events.isEmpty(), "no session ended: ${page.events}")
    }

    @Test
    fun aSignInRefusedOverAnotherAccountLeavesNeither() = runTest {
        val vault = RecordingVault(StoredSession(named("a"), SessionKind.Authenticated)).apply { refuseWriteOf = named("b").accessToken }
        val page = Page(this, vault)
        page.manager.restore()
        page.manager.adopt(named("b"), SessionKind.Authenticated)
        page.assertNobody()
        assertNull(vault.record)
        assertEquals(listOf("end AccountChanged"), page.journal, "what a had not sent is kept, as at any change of accounts")
        assertEquals<List<SessionEvent>>(listOf(SessionEvent.Ended(SessionEnd.StorageLost)), page.events)
        vault.refuseWriteOf = null
        page.manager.adopt(named("b"), SessionKind.Authenticated)
        assertEquals<SessionState>(SessionState.Authenticated(2, "b"), page.manager.state.value)
    }

    @Test
    fun aRefusedSignInAsTheSameAccountEndsItsSession() = runTest {
        val again = TokenPair(named("a").accessToken + "2", "refresh-again")
        val vault = RecordingVault(StoredSession(named("a"), SessionKind.Authenticated)).apply { refuseWriteOf = again.accessToken }
        val page = Page(this, vault)
        page.manager.restore()
        page.manager.adopt(again, SessionKind.Authenticated)
        page.assertNobody()
        assertNull(vault.record)
        assertEquals(listOf("end StorageLost"), page.journal)
    }
}

internal fun named(account: String): TokenPair =
    TokenPair(jwt(account, FakeClock().now(), kotlin.time.Instant.fromEpochSeconds(4_102_444_800)), "refresh-$account")

private fun assertNamesBothChoices(message: String) {
    assertTrue("SessionConfig(mode = SessionMode.HttpOnlyCookies)" in message, message)
    assertTrue("SessionConfig(mode = SessionMode.BearerTokens) together with a TokenVault of your own" in message, message)
}
