package stapel.auth.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertCountEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import stapel.auth.api.model.PasswordOtpMethod
import stapel.auth.api.model.PasswordChangedResponseStatus
import stapel.auth.api.model.PasswordChangedResponse
import stapel.auth.api.model.PasswordMethodsResponse
import stapel.auth.api.model.PasswordMethodMethod
import stapel.auth.api.model.PasswordMethod
import stapel.auth.api.model.SessionResponse
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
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
import stapel.app.di.DisabledAccountPanel
import stapel.app.di.StapelBrick
import stapel.app.di.StapelAppContent
import stapel.app.di.stapelApp
import stapel.auth.AuthConfig
import stapel.auth.StapelAuth
import stapel.auth.api.model.AuthCapabilities
import stapel.auth.api.model.JWTStatus
import stapel.auth.session.AuthState
import stapel.auth.api.model.JWTStatusTokens
import stapel.auth.api.model.User
import stapel.auth.api.model.TokenPairResponse
import kotlin.io.encoding.Base64
import stapel.auth.api.model.AuthType
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import stapel.di.StapelQualifiers
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import stapel.auth.ui.di.AuthBrick
import stapel.cache.session.CacheSessionBinding
import stapel.navigation.DestinationId
import stapel.navigation.NavAuthState
import kotlinx.serialization.Serializable
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.compose.navContribution
import stapel.ui.StapelText
import stapel.navigation.Route
import stapel.navigation.compose.NavContribution
import stapel.network.SessionMode
import stapel.network.di.NetworkQualifiers
import stapel.runtime.PlatformContext
import stapel.session.Erasure
import stapel.session.SessionConfig
import stapel.session.SessionManager
import stapel.session.SignInIdentifier
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVaultConfig
import stapel.session.vault.VaultRead
import stapel.session.vault.platformTokenVault
import stapel.runtime.defaultDispatchers
import stapel.auth.session.SignOutReason
import stapel.session.TokenPair
import stapel.session.SessionKind
import stapel.session.di.SessionQualifiers
import stapel.runtime.DeviceOnlyStore
import stapel.i18n.StringKey
import kotlin.random.Random
import stapel.shell.ShellTags
import stapel.session.vault.TokenVault
import stapel.result.TransportFailure
import stapel.testing.FakeAnswer
import stapel.testing.TestClock
import stapel.auth.api.model.AuthResponse
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.OtpSentResponse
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
        listOf("auth_api_v1_capabilities_retrieve", "auth_api_v1_me_retrieve", "auth_api_v1_logout_create").forEach { op ->
            fake.on(op) { FakeAnswer.Failure(TransportFailure.Offline("test")) }
        }
    }
}

private val MEMBER = User(
    id = "u1", username = "name-u1", email = "u1@example.com", authType = AuthType.Email, isEmailVerified = true,
    isPhoneVerified = false, isAnonymous = false, isStaff = false, isSuperuser = false, oauthProvider = null,
    createdAt = Instant.parse("2026-01-01T00:00:00Z"), lastLogin = null, contactsToConfirm = emptyList(),
)

private const val CAPABILITIES = """
{"registration":{"attribution":false,"closed_behavior":"silent","password_deanonymizes":false,"oauth":[],"phone":false,"email":true,"password":false,"sso":false,"anonymous":false,"email_mock":true,"phone_mock":true},
 "login":{"grant":false,"grant_existing_accounts":"login","legacy_token":false,"oauth":[],"phone":false,"email":true,"password":false,"sso":false,"qr":false,"passkey":false,"magic_link":false,"email_mock":true,"phone_mock":true},
 "mfa":{"totp":false,"passkey":false},
 "admin":{"api":false,"service_api_keys":false},"oauth_server":{"connections":false},
 "openid":{"discovery":false,"introspection":false},"password":{"management":true,"reset":true},
 "step_up":{"oauth":false,"password":false,"otp":true},
 "contact_change":{"delayed":false},"contact_proof":{"current_account":true},
 "methods":[{"id":"email","enabled":true,"placement":"main","order":0,"interaction":"inline","icon_svg":"","mock":true,"can_login":true,"can_register":true}],
 "otp":{"email_code_length":4,"phone_code_length":4,"totp_code_length":6,"ttl_seconds":600,"resend_cooldown_seconds":30},
 "posture":{"preset":"public_space","stage":"prototype"}}
"""

@Serializable
private data object HostHomeRoute : Route

/** The host's own screen: somewhere to go back to. */
private object HostHomeBrick : StapelBrick {
    override val key: String = "host"

    override fun modules(): List<Module> = emptyList()

    override fun navigation(context: BrickContext): NavContribution = navContribution("test:host", "0") {
        destination<HostHomeRoute>(
            id = "host.home", path = "/home", labelKey = "host.home", icon = NavIcons.Home,
            codec = PathCodec.constant(HostHomeRoute), requiresAuth = true, order = 0,
        ) { StapelText("home") }
    }
}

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
        session(SessionConfig(mode = SessionMode.BearerTokens))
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
        // Nothing is deleted: whether the person had signed out cannot be read either.
        assertEquals(AuthState.SignedOut(SignOutReason.StorageLost, Erasure.Unknown), state)
        assertEquals(1, onAllNodes(hasTestTag(AuthTestTags.NOTICE)).fetchSemanticsNodes().size)
        // To sign in again, and not a word of anything being deleted; in the language of the machine.
        val said = hasText("Your sign-in could not be kept on this device. Please sign in again.") or
            hasText("Не удалось сохранить вход на этом устройстве. Войдите снова.")
        assertEquals(1, onAllNodes(said).fetchSemanticsNodes().size)
    }

    /** The vault keeps the pair whatever it is told: the screen after the sign-out says so and what to do. */
    @Test
    fun aSignOutThatCouldNotRemoveTheSignInSaysSo() = signOutOverABusyVaultShows(AuthUiStrings.NoticeNotErased, markFails = false)

    @Test
    fun aSignOutThatCouldNotBeNotedEitherSaysThePersonMayComeBack() = signOutOverABusyVaultShows(AuthUiStrings.NoticeMayReturn, markFails = true)

    private fun signOutOverABusyVaultShows(notice: StringKey, markFails: Boolean) = runComposeUiTest {
        val stored = StoredSession(TokenPair("access", "refresh"), SessionKind.Authenticated)
        val busy = object : TokenVault {
            override suspend fun read(): VaultRead = VaultRead.Present(stored)
            override suspend fun write(session: StoredSession) {}
            override suspend fun clear(): Unit = error("busy")
        }
        val marks = object : DeviceOnlyStore {
            var text: String? = null
            override suspend fun read(key: String): String? = text
            override suspend fun write(key: String, value: String?) {
                check(!markFails) { "full" }
                text = value
            }
        }
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            session(SessionConfig(mode = SessionMode.BearerTokens))
            bricks(AuthBrick())
            overrides(offline { busy }, module { single<DeviceOnlyStore>(SessionQualifiers.SignOutMarks) { marks } })
            global(false)
        }
        try {
            setContent { StapelAppContent(app) }
            val auth = app.koin.get<StapelAuth>()
            awaitUntil(10_000) { auth.session.state.value is AuthState.SignedIn }
            app.koin.get<CoroutineScope>(StapelQualifiers.AppScope).launch { auth.signOut() }
            awaitUntil(10_000) { onAllNodes(hasText(app.strings.t(notice.key))).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            app.close()
        }
    }

    /** A button of the app's own, tapped twice: the person is asked once. */
    @Test
    fun aSecondTapDoesNotSignOutTwice() = runComposeUiTest {
        var asked = 0
        val answer = CompletableDeferred<Boolean>()
        val vault = InMemoryTokenVault(StoredSession(TokenPair("access", "refresh"), SessionKind.Authenticated))
        val config = AuthConfig(confirmSignOut = {
            asked++
            answer.await()
        })
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            session(SessionConfig(mode = SessionMode.BearerTokens))
            bricks(AuthBrick(config = config))
            overrides(offline { vault })
            global(false)
        }
        try {
            val auth = app.koin.get<StapelAuth>()
            var signOut = {}
            setContent {
                StapelAppContent(app)
                signOut = rememberSignOut(auth)
            }
            awaitUntil(10_000) { auth.session.state.value is AuthState.SignedIn }
            repeat(2) { runOnIdle { signOut() } }
            waitForIdle()
            assertEquals(1, asked)
            answer.complete(true)
            awaitUntil(10_000) { auth.session.state.value is AuthState.SignedOut }
        } finally {
            app.close()
        }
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
    fun aSessionThatDoesNotOpenSaysSoOffersARetryAndClosesByItself() = runComposeUiTest {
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
            // In the shell: no endless spinner, and no form nobody asked for.
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.UNOPENED)).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, onAllNodes(hasTestTag(ShellTags.Waiting)).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodes(hasTestTag(AuthTestTags.IDENTIFIER)).fetchSemanticsNodes().size)

            // A host that shows the screen itself gets the same.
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

    /** An app on cookies; [bare] answers the session's own calls. */
    private fun cookieApp(bare: FakeApiTransport) = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        bricks(AuthBrick(), HostHomeBrick)
        session(SessionConfig(mode = SessionMode.HttpOnlyCookies))
        overrides(
            offline { InMemoryTokenVault() },
            module {
                single<ApiTransport> { passwordRemovingApi(removed = null) }
                single<ApiTransport>(NetworkQualifiers.Bare) { bare }
            },
        )
        global(false)
    }

    /** Refused for good at start: the person signs in over it, and nobody was signed out for that. */
    @Test
    fun aSessionThatDoesNotOpenCanBeSignedInOver() = runComposeUiTest {
        val app = cookieApp(FakeApiTransport().apply { on("jwt_status") { FakeAnswer.Refusal(ErrorEnvelope(ErrorCode("error.404.not_found"), 404)) } })
        try {
            setContent { StapelAppContent(app) }
            val auth = app.koin.get<StapelAuth>()
            awaitUntil(10_000) { onAllNodes(hasTestTag(AuthTestTags.UNOPENED_SIGN_IN)).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(AuthTestTags.UNOPENED_SIGN_IN).performClick()
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.IDENTIFIER)).fetchSemanticsNodes().isNotEmpty() }
            assertEquals<AuthState>(AuthState.Undetermined, auth.session.state.value)
            signInByCode()
            awaitUntil(5_000) { auth.session.state.value is AuthState.SignedIn }
            awaitUntil(5_000) { onAllNodes(hasText("home")).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            app.close()
        }
    }

    /** Sign in, refused, sign in, refused: the same words on the same screen, and never the spinner in between. */
    @Test
    fun aPageThatMayNotRenewShowsTheReasonEveryTime() = runComposeUiTest {
        val bare = FakeApiTransport().apply {
            on("jwt_status") { FakeAnswer.Value(JWTStatus(authenticated = false)) }
            on("auth_api_v1_token_refresh_create") { FakeAnswer.Refusal(ErrorEnvelope(ErrorCode("error.403.refresh_origin_unproven"), 403)) }
        }
        val app = cookieApp(bare)
        try {
            setContent { StapelAppContent(app) }
            val auth = app.koin.get<StapelAuth>()
            repeat(2) {
                signInByCode()
                awaitUntil(5_000) { onAllNodes(hasText("home")).fetchSemanticsNodes().isNotEmpty() }
                app.koin.get<SessionManager>().refresh()
                awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.NOTICE)).fetchSemanticsNodes().isNotEmpty() }
                val asked = bare.calls.size
                waitForIdle()
                assertEquals<AuthState>(AuthState.SignedOut(SignOutReason.Expired), auth.session.state.value)
                assertEquals(1, onAllNodes(hasTestTag(AuthTestTags.SIGN_IN)).fetchSemanticsNodes().size)
                assertEquals(0, onAllNodes(hasTestTag(ShellTags.Waiting)).fetchSemanticsNodes().size)
                assertEquals(asked, bare.calls.size)
            }
        } finally {
            app.close()
        }
    }

    /**
     * A member sent to the sign-in address (a web link, a host's own button) submits the form: the server says
     * so, and "Continue" must leave the screen although no sign-in state changes.
     */
    @Test
    fun continuingFromAlreadySignedInLeavesTheScreenForAMember() = runComposeUiTest {
        val status = FakeApiTransport().apply {
            // Whose the cookies are is asked without the session.
            on("auth_api_v1_me_retrieve") { FakeAnswer.Value(MEMBER) }
            on("jwt_status") {
                FakeAnswer.Value(
                    JWTStatus(
                        authenticated = true,
                        profile = JsonObject(mapOf("id" to JsonPrimitive("u1"))),
                        tokens = JWTStatusTokens(true, false, 1_900_000_000, null),
                    ),
                )
            }
            on("auth_api_v1_token_refresh_create") {
                // An unsigned token naming the member; nothing here checks a signature.
                val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"user_id":"u1","exp":4000000000}""".encodeToByteArray())
                FakeAnswer.Value(TokenPairResponse(refresh = "r", access = "h.$payload.sig"))
            }
        }
        val api = FakeApiTransport().apply {
            on("auth_api_v1_capabilities_retrieve") { FakeAnswer.Value(WireJson.decodeFromString(AuthCapabilities.serializer(), CAPABILITIES)) }
            on("auth_api_v1_me_retrieve") { FakeAnswer.Value(MEMBER) }
            on("auth_api_v1_email_request_create") { FakeAnswer.Refusal(ErrorEnvelope(ErrorCode("error.409.already_signed_in"), 409)) }
        }
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            bricks(AuthBrick(), HostHomeBrick)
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
            setContent { StapelAppContent(app) }
            val auth = app.koin.get<StapelAuth>()
            awaitUntil(10_000) { auth.session.state.value is AuthState.SignedIn && app.navigator.value != null }
            waitForIdle()
            runOnIdle { app.navigator.value!!.navigate(SignInRoute) }
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.IDENTIFIER)).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasTestTag(AuthTestTags.IDENTIFIER) and hasSetTextAction()).performTextInput("b@example.com")
            onNodeWithTag(AuthTestTags.SEND_CODE).performClick()
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.CONTINUE_SIGNED_IN)).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(AuthTestTags.CONTINUE_SIGNED_IN).performClick()
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.SIGN_IN)).fetchSemanticsNodes().isEmpty() }
            assertEquals(listOf<Route>(HostHomeRoute), app.navigator.value!!.state.value.visible.map { it.route }, "back where they were")
        } finally {
            app.close()
        }
    }

    /** What another library says of a disabled account: recorded, and resolved by a tap. */
    private class Panel : DisabledAccountPanel {
        val told = mutableListOf<SignInIdentifier?>()

        @Composable
        override fun Content(refused: SignInIdentifier?, onResolved: () -> Unit) {
            androidx.compose.runtime.LaunchedEffect(refused) { told += refused }
            if (refused != null) stapel.ui.StapelButton("resolve", onResolved, testTag = "resolve", event = stapel.runtime.Untracked("test"))
        }
    }

    /** The account can be disabled before a code is sent or when it is checked: both steps tell the panel. */
    @Test
    fun aSignInRefusedForADisabledAccountIsToldToThePanelAndDroppedWhenResolved() = runComposeUiTest {
        val disabled = FakeAnswer.Refusal(ErrorEnvelope(ErrorCode("error.401.account_disabled"), 401))
        var refuseRequest = true
        val api = passwordRemovingApi().apply {
            on("auth_api_v1_email_request_create") { if (refuseRequest) disabled else FakeAnswer.Value(OtpSentResponse(message = "sent", target = "u***@example.com")) }
            on("auth_api_v1_email_verify_create") { disabled }
        }
        val panel = Panel()
        val other = object : StapelBrick {
            override val key: String = "other"
            override fun modules(): List<Module> = listOf(module { single<DisabledAccountPanel> { panel } })
            override fun navigation(context: BrickContext): NavContribution? = null
        }
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            session(SessionConfig(mode = SessionMode.BearerTokens))
            bricks(AuthBrick(), other)
            overrides(offline { InMemoryTokenVault() }, module { single<ApiTransport> { api } })
            global(false)
        }
        try {
            setContent { StapelAppContent(app) }
            awaitUntil(10_000) { onAllNodes(hasTestTag(AuthTestTags.IDENTIFIER)).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf<SignInIdentifier?>(null), panel.told, "told of a refusal there is none of")
            onNode(hasTestTag(AuthTestTags.IDENTIFIER) and hasSetTextAction()).performTextInput("u1@example.com")
            onNodeWithTag(AuthTestTags.SEND_CODE).performClick()
            awaitUntil(5_000) { panel.told.last() == SignInIdentifier(SignInIdentifier.Kind.Email, "u1@example.com") }
            onNodeWithTag("resolve").performScrollTo().performClick()
            awaitUntil(5_000) { panel.told.last() == null }
            refuseRequest = false
            onNodeWithTag(AuthTestTags.SEND_CODE).performClick()
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.CODE_FIELD)).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasTestTag(AuthTestTags.CODE_FIELD) and hasSetTextAction()).performTextInput("0000")
            awaitUntil(5_000) { panel.told.last() == SignInIdentifier(SignInIdentifier.Kind.Email, "u1@example.com") }
            onNodeWithTag("resolve").performScrollTo().performClick()
            awaitUntil(5_000) { panel.told.last() == null }
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.IDENTIFIER)).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            app.close()
        }
    }

    @Test
    fun onlyADisabledAccountOfTheMethodInUseIsARefusal() {
        val disabled = stapel.auth.error.AuthError.of(refusal("error.401.account_disabled", 401))
        val other = stapel.auth.error.AuthError.of(refusal("error.401.invalid_credentials", 401))
        val none = stapel.auth.presentation.OtpSignInState.Idle()
        fun password(error: stapel.auth.error.AuthError) = stapel.auth.presentation.PasswordSignInState.Failed("anna", error)
        assertEquals(SignInIdentifier(SignInIdentifier.Kind.EmailOrUsername, "anna"), disabledIdentifier(SignInMethod.Password, none, password(disabled)))
        val sms = stapel.auth.presentation.OtpSignInState.RequestFailed(stapel.auth.model.OtpChannel.Phone, "+15550100", disabled)
        assertEquals(SignInIdentifier(SignInIdentifier.Kind.Phone, "+15550100"), disabledIdentifier(SignInMethod.Phone, sms, password(other)))
        assertEquals(null, disabledIdentifier(SignInMethod.Password, none, password(other)))
        assertEquals(null, disabledIdentifier(SignInMethod.Email, none, password(disabled)))
        assertEquals(null, disabledIdentifier(null, none, password(disabled)))
    }

    /** A transport on which a code sign-in succeeds and the answer says the password was removed. */
    private fun passwordRemovingApi(removed: List<String>? = listOf("password"), released: Boolean = false, me: User = MEMBER) = FakeApiTransport().apply {
        val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"user_id":"u1","exp":4000000000}""".encodeToByteArray())
        on("auth_api_v1_capabilities_retrieve") { FakeAnswer.Value(WireJson.decodeFromString(AuthCapabilities.serializer(), CAPABILITIES)) }
        on("auth_api_v1_me_retrieve") { FakeAnswer.Value(me) }
        on("auth_api_v1_sessions_list") { FakeAnswer.Value(emptyList<SessionResponse>()) }
        on("auth_api_v1_password_methods_retrieve") {
            FakeAnswer.Value(PasswordMethodsResponse(listOf(PasswordMethod(PasswordMethodMethod.Email, "u***@example.com")), hasPassword = false))
        }
        on("auth_api_v1_password_change_otp_request_create") { FakeAnswer.Value(OtpSentResponse(message = "sent", target = "u***@example.com")) }
        on("auth_api_v1_password_change_otp_verify_create") {
            FakeAnswer.Value(PasswordChangedResponse(PasswordChangedResponseStatus.PasswordChanged))
        }
        on("auth_api_v1_email_request_create") { FakeAnswer.Value(OtpSentResponse(message = "sent", target = "u***@example.com")) }
        on("auth_api_v1_email_verify_create") {
            FakeAnswer.Value(
                AuthResponse(
                    me, AuthResponseStatus.LoggedIn, TokenPairResponse(refresh = "r", access = "h.$payload.sig"),
                    credentialsRemoved = removed, contactReleasedFromAnotherAccount = released,
                ),
            )
        }
    }

    private suspend fun androidx.compose.ui.test.ComposeUiTest.signInByCode() {
        awaitUntil(10_000) { onAllNodes(hasTestTag(AuthTestTags.IDENTIFIER)).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasTestTag(AuthTestTags.IDENTIFIER) and hasSetTextAction()).performTextInput("u1@example.com")
        onNodeWithTag(AuthTestTags.SEND_CODE).performClick()
        awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.CODE_FIELD)).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasTestTag(AuthTestTags.CODE_FIELD) and hasSetTextAction()).performTextInput("0000")
    }

    /** What is shown and what "Try again" does go by one countdown: a clock set back afterwards changes neither. */
    @Test
    fun aLockCountsDownToAnotherTryWhichWorksEvenWhenTheClockIsSetBack() = runComposeUiTest {
        val clock = TestClock()
        val limited = FakeAnswer.Refusal(ErrorEnvelope(ErrorCode("error.429.rate_limit"), 429, ErrorParams(mapOf("retry_after" to "30"))))
        var asked = 0
        val api = passwordRemovingApi().apply {
            on("auth_api_v1_email_request_create") {
                if (++asked == 1) limited else FakeAnswer.Value(OtpSentResponse(message = "sent", target = "u***@example.com"))
            }
        }
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            session(SessionConfig(mode = SessionMode.BearerTokens))
            bricks(AuthBrick())
            overrides(offline { InMemoryTokenVault() }, module { single<ApiTransport> { api }; single<Clock> { clock } })
            global(false)
        }
        // The presenter's timer runs on the test's own time, and reads [clock].
        fun pass(time: Duration) {
            clock.advance(time)
            mainClock.advanceTimeBy(1_100)
        }
        fun waits(seconds: Int) = onAllNodes(hasTestTag(AuthTestTags.LOCKED_WAIT) and hasText(" $seconds ", substring = true)).fetchSemanticsNodes().isNotEmpty()
        val announced = SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription) and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        try {
            setContent { StapelAppContent(app) }
            awaitUntil(10_000) { onAllNodes(hasTestTag(AuthTestTags.IDENTIFIER)).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasTestTag(AuthTestTags.IDENTIFIER) and hasSetTextAction()).performTextInput("u1@example.com")
            onNodeWithTag(AuthTestTags.SEND_CODE).performClick()
            awaitUntil(5_000) { waits(30) }
            onAllNodes(announced).assertCountEquals(0)
            pass(12.seconds)
            awaitUntil(5_000) { waits(18) }
            onNodeWithTag(AuthTestTags.LOCKED_RETRY).assertDoesNotExist()
            pass(18.seconds)
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.LOCKED_RETRY)).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(AuthTestTags.LOCKED_WAIT).assertDoesNotExist()
            onAllNodes(announced).assertCountEquals(1)
            clock.advance((-1).hours)
            onNodeWithTag(AuthTestTags.LOCKED_RETRY).performClick()
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.CODE_FIELD)).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(2, asked)
        } finally {
            app.close()
        }
    }

    /** Navigation closes sign-in when a session appears; it must not do so before the person was told. */
    @Test
    fun aRemovedPasswordIsSaidBeforeSignInCloses() = runComposeUiTest {
        val api = passwordRemovingApi()
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            session(SessionConfig(mode = SessionMode.BearerTokens))
            bricks(AuthBrick(), HostHomeBrick)
            overrides(offline { InMemoryTokenVault() }, module { single<ApiTransport> { api } })
            global(false)
        }
        try {
            setContent { StapelAppContent(app) }
            signInByCode()
            val auth = app.koin.get<StapelAuth>()
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.PASSWORD_REMOVED)).fetchSemanticsNodes().isNotEmpty() }
            awaitUntil(5_000) { auth.session.state.value is AuthState.SignedIn }
            waitForIdle()
            assertEquals(NavAuthState.Anonymous, app.navAuth.authState().value, "navigation waits")
            onNodeWithTag(AuthTestTags.PASSWORD_REMOVED_CONTINUE).performClick()
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.SIGN_IN)).fetchSemanticsNodes().isEmpty() }
            assertEquals(NavAuthState.Member, app.navAuth.authState().value)
            assertTrue(auth.removedCredentials.pending.value.isEmpty(), "said once")
        } finally {
            app.close()
        }
    }

    @Test
    fun aHostPlacingTheScreenIsToldOfTheSignInOnlyAfterTheNoticeIsRead() = runComposeUiTest {
        val api = passwordRemovingApi()
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            session(SessionConfig(mode = SessionMode.BearerTokens))
            bricks(AuthBrick())
            overrides(offline { InMemoryTokenVault() }, module { single<ApiTransport> { api } })
            global(false)
        }
        try {
            var bare by mutableStateOf(false)
            var signedIn = 0
            val h = Harness()
            setContent { if (bare) h.Render() else StapelAppContent(app) }
            val auth = app.koin.get<StapelAuth>()
            awaitUntil(10_000) { auth.session.state.value == AuthState.SignedOut(null) }
            h.content = { AuthSignIn(auth, onSignedIn = { signedIn++ }) }
            bare = true
            signInByCode()
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.PASSWORD_REMOVED)).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            assertEquals(0, signedIn)
            onNodeWithTag(AuthTestTags.PASSWORD_REMOVED_CONTINUE).performClick()
            awaitUntil(5_000) { signedIn == 1 }
        } finally {
            app.close()
        }
    }

    private fun noticeApp(api: FakeApiTransport, vararg bricks: StapelBrick) = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        session(SessionConfig(mode = SessionMode.BearerTokens))
        bricks(AuthBrick(), *bricks)
        overrides(offline { InMemoryTokenVault() }, module { single<ApiTransport> { api } })
        global(false)
    }

    private suspend fun androidx.compose.ui.test.ComposeUiTest.shown(tag: String) =
        awaitUntil(5_000) { onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun androidx.compose.ui.test.ComposeUiTest.absent(tag: String) = onAllNodes(hasTestTag(tag)).assertCountEquals(0)

    @Test
    fun aReleasedContactIsSaidBeforeSignInCloses() = runComposeUiTest {
        val app = noticeApp(passwordRemovingApi(removed = null, released = true), HostHomeBrick)
        try {
            setContent { StapelAppContent(app) }
            signInByCode()
            val auth = app.koin.get<StapelAuth>()
            shown(AuthTestTags.CONTACT_RELEASED)
            awaitUntil(5_000) { auth.session.state.value is AuthState.SignedIn }
            waitForIdle()
            assertEquals(NavAuthState.Anonymous, app.navAuth.authState().value, "navigation waits")
            onNodeWithTag(AuthTestTags.CONTACT_RELEASED_CONTINUE).performClick()
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.SIGN_IN)).fetchSemanticsNodes().isEmpty() }
            assertEquals(NavAuthState.Member, app.navAuth.authState().value)
            assertEquals(false, auth.releasedContact.pending.value, "said once")
        } finally {
            app.close()
        }
    }

    /** The sign-in screen is gone before the notice was read: the account control of the next screen tells it. */
    @Test
    fun anUnreadNoticeIsShownByTheAccountControlOnce() = runComposeUiTest {
        val app = noticeApp(passwordRemovingApi(released = true))
        try {
            var bare by mutableStateOf(false)
            val h = Harness()
            setContent { if (bare) h.Render() else StapelAppContent(app) }
            val auth = app.koin.get<StapelAuth>()
            awaitUntil(10_000) { auth.session.state.value == AuthState.SignedOut(null) }
            h.content = {
                val state by auth.session.state.collectAsState()
                if (state is AuthState.SignedIn) AuthAccountMenu(auth) else AuthSignIn(auth, onSignedIn = {})
            }
            bare = true
            signInByCode()
            shown(AuthTestTags.PASSWORD_REMOVED)
            onNodeWithTag(AuthTestTags.PASSWORD_REMOVED_CONTINUE).performClick()
            awaitUntil(5_000) { auth.removedCredentials.pending.value.isEmpty() }
            waitForIdle()
            // The second notice follows the first.
            shown(AuthTestTags.CONTACT_RELEASED)
            onNodeWithTag(AuthTestTags.CONTACT_RELEASED_CONTINUE).performClick()
            awaitUntil(5_000) { !auth.releasedContact.pending.value }
            waitForIdle()
            absent(AuthTestTags.ACCOUNT_NOTICE)
        } finally {
            app.close()
        }
    }

    @Test
    fun aNewPasswordIsSetFromTheNoticeBeforeSignInCloses() = runComposeUiTest {
        val app = noticeApp(passwordRemovingApi(), HostHomeBrick)
        try {
            setContent { StapelAppContent(app) }
            signInByCode()
            val auth = app.koin.get<StapelAuth>()
            shown(AuthTestTags.SET_PASSWORD_OPEN)
            onNodeWithTag(AuthTestTags.SET_PASSWORD_OPEN).performClick()
            setAPassword()
            assertEquals(NavAuthState.Anonymous, app.navAuth.authState().value, "navigation waits for the screen")
            onNodeWithTag(AuthTestTags.SET_PASSWORD_CLOSE).performScrollTo().performClick()
            awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.SIGN_IN)).fetchSemanticsNodes().isEmpty() }
            assertEquals(NavAuthState.Member, app.navAuth.authState().value)
            assertTrue(auth.removedCredentials.pending.value.isEmpty())
        } finally {
            app.close()
        }
    }

    private suspend fun androidx.compose.ui.test.ComposeUiTest.setAPassword() {
        shown("${AuthTestTags.SET_PASSWORD_SEND}.email")
        onNodeWithTag("${AuthTestTags.SET_PASSWORD_SEND}.email").performClick()
        shown(AuthTestTags.SET_PASSWORD_CODE)
        onNode(hasTestTag(AuthTestTags.SET_PASSWORD_CODE) and hasSetTextAction()).performTextInput("0000")
        onNode(hasTestTag(AuthTestTags.PASSWORD) and hasSetTextAction()).performTextInput("correct horse")
        onNode(hasTestTag(AuthTestTags.PASSWORD_CONFIRM) and hasSetTextAction()).performTextInput("correct horse")
        onNodeWithTag(AuthTestTags.SET_PASSWORD_SUBMIT).performScrollTo().performClick()
        shown(AuthTestTags.SET_PASSWORD_CLOSE)
        awaitUntil(5_000) { onAllNodes(hasTestTag(AuthTestTags.SET_PASSWORD_CODE)).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun securityListsTheContactsToAddAndSetsAPassword() = runComposeUiTest {
        val user = MEMBER.copy(contactsToConfirm = listOf(PasswordOtpMethod.Phone))
        val app = noticeApp(passwordRemovingApi(me = user))
        try {
            var bare by mutableStateOf(false)
            var security by mutableStateOf(false)
            val h = Harness()
            setContent { if (bare) h.Render() else StapelAppContent(app) }
            val auth = app.koin.get<StapelAuth>()
            awaitUntil(10_000) { auth.session.state.value == AuthState.SignedOut(null) }
            h.content = { if (security) AuthSessions(auth) else AuthSignIn(auth, onSignedIn = {}) }
            bare = true
            signInByCode()
            shown(AuthTestTags.PASSWORD_REMOVED)
            security = true
            shown(AuthTestTags.CONTACTS_TO_CONFIRM)
            shown(AuthTestTags.PASSWORD_REMOVED_CONTINUE)
            onNodeWithTag(AuthTestTags.SET_PASSWORD_OPEN).performScrollTo().performClick()
            setAPassword()
            onNodeWithTag(AuthTestTags.SET_PASSWORD_CLOSE).performScrollTo().performClick()
            shown(AuthTestTags.SESSIONS)
            assertTrue(auth.removedCredentials.pending.value.isEmpty())
            absent(AuthTestTags.PASSWORD_REMOVED)
        } finally {
            app.close()
        }
    }

    /** A host's screen that draws the steps it knew of and nothing for any other. */
    private object OldSignInScreen : AuthScreens by DefaultAuthScreens {
        @Composable
        override fun SignIn(state: SignInState, onEvent: (SignInEvent) -> Unit, slots: AuthSlots) {
            when (state.step) {
                is SignInStep.Form, is SignInStep.Code -> DefaultAuthScreens.SignIn(state, onEvent, slots)
                else -> Unit
            }
        }
    }

    @Test
    fun aReplacedSignInScreenStillGetsTheNoticesAndSignInCompletes() = runComposeUiTest {
        val app = noticeApp(passwordRemovingApi(released = true))
        try {
            var bare by mutableStateOf(false)
            var done = 0
            val h = Harness()
            setContent { if (bare) h.Render() else StapelAppContent(app) }
            val auth = app.koin.get<StapelAuth>()
            awaitUntil(10_000) { auth.session.state.value == AuthState.SignedOut(null) }
            h.content = { CompositionLocalProvider(LocalAuthScreens provides OldSignInScreen) { AuthSignIn(auth, onSignedIn = { done++ }) } }
            bare = true
            signInByCode()
            shown(AuthTestTags.PASSWORD_REMOVED)
            assertEquals(0, done)
            onNodeWithTag(AuthTestTags.PASSWORD_REMOVED_CONTINUE).performClick()
            shown(AuthTestTags.CONTACT_RELEASED)
            onNodeWithTag(AuthTestTags.CONTACT_RELEASED_CONTINUE).performClick()
            awaitUntil(5_000) { done == 1 }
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
