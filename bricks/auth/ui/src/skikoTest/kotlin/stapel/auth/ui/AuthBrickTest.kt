package stapel.auth.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.app.di.BrickContext
import stapel.app.di.BrickSession
import stapel.app.di.StapelBrick
import stapel.app.di.StapelAppContent
import stapel.app.di.stapelApp
import stapel.auth.StapelAuth
import stapel.auth.api.model.AuthCapabilities
import stapel.auth.api.model.JWTStatus
import stapel.auth.session.AuthState
import stapel.auth.ui.di.AuthBrick
import stapel.cache.session.CacheSessionBinding
import stapel.navigation.DestinationId
import stapel.navigation.NavAuthState
import stapel.navigation.compose.NavContribution
import stapel.network.SessionMode
import stapel.network.di.NetworkQualifiers
import stapel.runtime.PlatformContext
import stapel.session.SessionConfig
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVaultConfig
import stapel.session.vault.VaultRead
import stapel.session.vault.platformTokenVault
import stapel.runtime.defaultDispatchers
import stapel.auth.session.SignOutReason
import kotlin.random.Random
import stapel.shell.ShellTags
import stapel.session.vault.TokenVault
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.testEnvironment
import stapel.wire.ApiTransport
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A transport answering the calls the sign-in screen makes with a typed offline failure. */
private class OfflineTransport(private val fake: FakeApiTransport = FakeApiTransport()) : ApiTransport by fake {
    init {
        listOf("auth_api_v1_capabilities_retrieve", "auth_api_v1_me_retrieve").forEach { op ->
            fake.on(op) { FakeAnswer.Failure(TransportFailure.Offline("test")) }
        }
    }
}

private const val CAPABILITIES = """
{"registration":{"oauth":[],"phone":false,"email":true,"password":false,"sso":false,"anonymous":false,"email_mock":true,"phone_mock":true},
 "login":{"oauth":[],"phone":false,"email":true,"password":false,"sso":false,"qr":false,"passkey":false,"magic_link":false,"email_mock":true,"phone_mock":true},
 "mfa":{"totp":false,"passkey":false},
 "methods":[{"id":"email","enabled":true,"placement":"main","order":0,"interaction":"inline","icon_svg":"","mock":true,"can_login":true,"can_register":true}],
 "otp":{"email_code_length":4,"phone_code_length":4,"totp_code_length":6,"ttl_seconds":600,"resend_cooldown_seconds":30},
 "posture":{"preset":"public_space","stage":"prototype"}}
"""

/** `AuthBrick()` is the whole auth wiring of an app: nothing else is installed for auth here. */
@OptIn(ExperimentalTestApi::class)
class AuthBrickTest {
    private fun offline(vault: () -> TokenVault): Module = module {
        single<TokenVault> { vault() }
        // Offline: the sign-in screen renders its retry state and nothing leaves the test.
        single<ApiTransport> { OfflineTransport() }
    }

    private fun app(vararg bricks: StapelBrick, vault: () -> TokenVault = { InMemoryTokenVault() }) = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        bricks(*bricks)
        overrides(offline(vault))
        global(false)
    }

    private suspend fun androidx.compose.ui.test.ComposeUiTest.firstLaunch(vault: () -> TokenVault): AuthState {
        val app = app(AuthBrick(), vault = vault)
        try {
            setContent { StapelAppContent(app) }
            awaitUntil(10_000) { onAllNodes(hasTestTag(AuthTestTags.SIGN_IN)).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            return app.koin.get<StapelAuth>().session.state.value
        } finally {
            app.close()
        }
    }

    @Test
    fun aNeverWrittenPlatformVaultIsNoSessionAndShowsPlainSignIn() = runComposeUiTest {
        // The JVM platform vault (owner-only file) under a namespace nothing ever wrote.
        val state = firstLaunch { platformTokenVault(PlatformContext(), defaultDispatchers(), TokenVaultConfig(namespace = "stapel.test.never-${Random.nextLong()}")) }
        assertEquals(AuthState.SignedOut(null), state)
        assertEquals(0, onAllNodes(hasTestTag(AuthTestTags.NOTICE)).fetchSemanticsNodes().size, "no notice on a first launch")
    }

    @Test
    fun anUnreadableStoredSessionIsReportedAsLost() = runComposeUiTest {
        // The inversion: a record that exists but cannot be read is a lost session and is said so.
        val state = firstLaunch {
            object : TokenVault {
                override suspend fun read(): VaultRead = VaultRead.Unreadable("key invalidated")
                override suspend fun write(session: StoredSession) {}
                override suspend fun clear() {}
            }
        }
        assertEquals(AuthState.SignedOut(SignOutReason.StorageLost), state)
        assertEquals(1, onAllNodes(hasTestTag(AuthTestTags.NOTICE)).fetchSemanticsNodes().size)
    }

    @Test
    fun theDescriptorAloneWiresAuthNavigationStringsAndErrorTexts() {
        app(AuthBrick()).use { app ->
            assertNotNull(app.koin.getOrNull<StapelAuth>(), "authModule() comes from the descriptor")
            assertNotNull(app.koin.getOrNull<CacheSessionBinding>(), "exactly one cache-session binding (the builder's)")
            assertEquals(AuthNavIds.Login, app.policy.signIn)
            assertEquals(listOf(AUTH_UI_ARTIFACT), app.contributions.map { it.manifest.artifact })
            val ids = app.contributions.single().manifest.destinations.map { it.id }
            assertEquals(listOf(AuthNavIds.Login, AuthNavIds.Security), ids)
            assertEquals(listOf(AuthNavIds.ACCOUNT_MENU), app.slots.filled[AuthNavIds.AccountMenuSlot]?.map { it.value })
            assertTrue(app.strings.t(AuthUiStrings.NavLogin.key) != AuthUiStrings.NavLogin.key, "the auth bundle is registered")
        }
    }

    @Test
    fun authAloneKeepsTheAccountMenuSoSignOutStaysReachable() {
        // No library hangs anything from account.root, so the section is not installed; the menu (and
        // its sign-out) stays in topbar.end, only its "Account" action goes. Resolved as the host does.
        app(AuthBrick()).use { app ->
            val nav = stapel.navigation.resolveNav(app.contributions.map { it.manifest })
            val menu = nav.embeds.single { it.id.value == AuthNavIds.ACCOUNT_MENU }
            assertEquals(AuthNavIds.AccountMenuSlot, menu.slot)
            assertEquals(null, menu.opens)
            assertTrue(DestinationId("account.root") !in nav.byId)
        }
    }

    @Test
    fun theContentRestoresTheSessionAndShowsSignIn() = runComposeUiTest {
        val app = app(AuthBrick())
        try {
            setContent { StapelAppContent(app) }
            awaitUntil(10_000) { onAllNodes(hasTestTag(AuthTestTags.SIGN_IN)).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(AuthState.SignedOut(null), app.koin.get<StapelAuth>().session.state.value)
            assertEquals(NavAuthState.Anonymous, app.navAuth.authState().value)
            // Hosted in the shell, the chrome owns the title: the top bar shows the screen's title, the
            // screen draws no second heading.
            val title = app.strings.t(AuthUiStrings.LoginTitle.key)
            awaitUntil(5_000) { onAllNodes(hasTestTag(ShellTags.Title) and hasText(title)).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, onAllNodes(hasTestTag(AuthTestTags.TITLE)).fetchSemanticsNodes().size)
            assertEquals(1, onAllNodes(hasText(title)).fetchSemanticsNodes().size, "the sign-in title is drawn once")
        } finally {
            app.close()
        }
    }

    @Test
    fun anUndeterminedCookieSessionWaitsAndOffersARetryButNeverTheSignInForm() = runComposeUiTest {
        val status = FakeApiTransport().apply { on("jwt_status") { FakeAnswer.Failure(TransportFailure.Offline("test")) } }
        // The methods load: only the session's state keeps the form away.
        val api = FakeApiTransport().apply {
            on("auth_api_v1_capabilities_retrieve") { FakeAnswer.Value(WireJson.decodeFromString(AuthCapabilities.serializer(), CAPABILITIES)) }
        }
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            bricks(AuthBrick())
            session(SessionConfig(mode = SessionMode.HttpOnlyCookies))
            overrides(
                offline { InMemoryTokenVault() },
                module {
                    single<ApiTransport> { api }
                    single<ApiTransport>(NetworkQualifiers.Bare) { status }
                },
            )
            global(false)
        }
        try {
            var bare by mutableStateOf(false)
            val h = Harness()
            setContent { if (bare) h.Render() else StapelAppContent(app) }
            val auth = app.koin.get<StapelAuth>()
            awaitUntil(10_000) { auth.session.state.value == AuthState.Undetermined }
            waitForIdle()
            assertEquals(1, onAllNodes(hasTestTag(ShellTags.Waiting)).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodes(hasTestTag(AuthTestTags.SIGN_IN)).fetchSemanticsNodes().size)

            // A host that shows the screen itself gets the retry surface in place of the form.
            h.content = { AuthSignIn(auth, onSignedIn = {}) }
            bare = true
            val retry = hasText("Try again") or hasText("Retry")
            awaitUntil(5_000) { onAllNodes(retry).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, onAllNodes(hasTestTag(AuthTestTags.IDENTIFIER)).fetchSemanticsNodes().size)
            status.on("jwt_status") { FakeAnswer.Value(JWTStatus(authenticated = false)) }
            onNode(retry).performClick()
            awaitUntil(5_000) { auth.session.state.value == AuthState.SignedOut(null) }
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.IDENTIFIER)).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            app.close()
        }
    }

    @Test
    fun aSecondSignInBrickIsRefused() {
        val other = object : StapelBrick {
            override val key: String = "other"
            override fun modules(): List<Module> = emptyList()
            override fun navigation(context: BrickContext): NavContribution? = null
            override fun session(context: BrickContext): BrickSession = object : BrickSession {
                override val signIn: DestinationId = DestinationId("other.login")
                override fun authState(): StateFlow<NavAuthState> = MutableStateFlow(NavAuthState.Anonymous)
                override suspend fun restore() {}
            }
        }
        val e = assertFailsWith<IllegalArgumentException> { app(AuthBrick(), other) }
        assertTrue("more than one brick owns sign-in" in e.message.orEmpty(), e.message)
    }
}
