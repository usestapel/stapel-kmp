package stapel.gdpr.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.koin.dsl.module
import stapel.app.di.DisabledAccountPanel
import stapel.app.di.StapelApp
import stapel.app.di.stapelApp
import stapel.gdpr.AccountClosure
import stapel.gdpr.ClosureCancellation
import stapel.gdpr.ClosureOptions
import stapel.gdpr.di.GdprQualifiers
import stapel.gdpr.ui.di.GdprBrick
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.network.HttpTransport
import stapel.network.SessionMode
import stapel.network.WireOutcome
import stapel.result.StapelResult
import stapel.runtime.PlatformContext
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.SignInIdentifier
import stapel.session.SignInIdentifiers
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.testing.FakeTransport
import stapel.testing.testEnvironment
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

private val ANNA = SignInIdentifier(SignInIdentifier.Kind.Email, "anna@example.com")

/** `GdprBrick()` is the whole closure wiring of an app: the page closes, the panel of the sign-in screen cancels. */
@OptIn(ExperimentalTestApi::class)
class GdprBrickTest {
    private val wire = FakeTransport().apply {
        fallback = { r ->
            val cancelled = r.url.endsWith("/cancel-close")
            val status = if (cancelled) "cancelled" else "grace"
            val body = """{"status":"$status","initiated_at":"2027-02-06T00:00:00Z","grace_ends_at":"2027-03-08T00:00:00Z","can_cancel":true,"closure_token":"secret"}"""
            WireOutcome.Response(if (r.url.endsWith("/close")) 202 else 200, listOf("Content-Type" to "application/json"), body.encodeToByteArray())
        }
    }

    private fun app(): StapelApp = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        session(SessionConfig(mode = SessionMode.BearerTokens))
        // In a browser the tests' page and the API are two origins: this API allows the token's header.
        bricks(GdprBrick(ClosureOptions(cancellation = ClosureCancellation.DeviceToken(allowedCrossOrigin = true))))
        overrides(module {
            single<TokenVault> { InMemoryTokenVault() }
            single<TokenVault>(GdprQualifiers.ClosureVault) { InMemoryTokenVault() }
            single<HttpTransport> { wire }
            single<TokenRefresher> { TokenRefresher { RefreshOutcome.Rejected(SessionEnd.AccountDisabled) } }
            single<SignInIdentifiers> { SignInIdentifiers { StapelResult.Ok(setOf(ANNA)) } }
        })
        global(false)
    }

    private suspend fun ComposeUiTest.await(tag: String, there: Boolean = true) {
        val deadline = TimeSource.Monotonic.markNow() + 10_000.milliseconds
        while (true) {
            awaitIdle()
            if (onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() == there) return
            if (deadline.hasPassedNow()) throw AssertionError("$tag there=$there")
            withContext(Dispatchers.Default) { delay(10) }
        }
    }

    @Test
    fun theDescriptorAloneWiresTheDomainNavigationAndStrings() {
        app().use {
            assertNotNull(it.koin.getOrNull<AccountClosure>())
            assertNotNull(it.koin.getOrNull<DisabledAccountPanel>())
            assertEquals(listOf(GdprNavIds.Privacy), it.contributions.single().manifest.destinations.map { d -> d.id })
            assertTrue(it.strings.t(GdprStrings.Privacy) != GdprStrings.Privacy.key, "the bundle is registered")
        }
    }

    @Test
    fun thePersonClosesOnThePageAndCancelsOnTheSignInScreen() = runComposeUiTest {
        val app = app()
        try {
            val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"user_id":"anna"}""".encodeToByteArray())
            val sessions = app.koin.get<SessionManager>()
            sessions.restore()
            sessions.adopt(TokenPair("h.$payload.s", "refresh"), SessionKind.Authenticated)
            val closure = app.koin.get<AccountClosure>()
            val panel = app.koin.get<DisabledAccountPanel>()
            var signIn by mutableStateOf(false)
            var refused by mutableStateOf<SignInIdentifier?>(null)
            var resolved = 0
            setContent {
                val strings = StapelStrings { register(CoreUiBundle); register(GdprUiBundle) }
                StapelTheme(skin = FoundationSkin, strings = strings) { if (signIn) panel.Content(refused) { resolved++ } else PrivacyPage(closure) }
            }
            await(GdprTestTags.CLOSE)
            onNodeWithTag(GdprTestTags.CLOSE).performClick()
            await(GdprTestTags.CONFIRM)
            onNodeWithTag(GdprTestTags.CONFIRM_UNDERSTOOD).performClick()
            awaitIdle()
            onNodeWithTag(GdprTestTags.CONFIRM_OK).performClick()
            await(GdprTestTags.STATUS)
            assertIs<SessionState.Unauthenticated>(sessions.state.value)
            signIn = true
            await(GdprTestTags.CANCEL)
            onNodeWithContentDescription("Dismiss").performClick()
            await(GdprTestTags.CANCEL, there = false)
            refused = ANNA
            await(GdprTestTags.CANCEL)
            onNodeWithTag(GdprTestTags.CANCEL).performClick()
            await(GdprTestTags.CANCEL, there = false)
            await(GdprTestTags.ON_SIGN_IN)
            assertEquals(1, resolved)
            assertEquals(1, wire.requests.count { it.url.endsWith("/cancel-close") })
        } finally {
            app.close()
        }
    }
}
