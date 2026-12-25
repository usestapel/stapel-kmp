package stapel.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.koin.dsl.module
import stapel.app.di.StapelApp
import stapel.app.di.StapelAppContent
import stapel.app.di.stapelApp
import stapel.auth.ui.AuthTestTags
import stapel.auth.ui.AuthUiEvents
import stapel.auth.ui.di.AuthBrick
import stapel.cdn.di.cdnModule
import stapel.network.HttpTransport
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.profiles.ui.ProfilesUiEvents
import stapel.profiles.ui.di.ProfilesBrick
import stapel.runtime.Analytics
import stapel.runtime.PlatformContext
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.shell.ShellEvents
import stapel.testing.testEnvironment
import stapel.ui.StapelUiEvents
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * UI analytics on the ASSEMBLED app: built as a generated app builds it (`stapelApp { bricks(AuthBrick(),
 * ProfilesBrick()); modules(cdnModule()) }`), drawn by `StapelAppContent` in a phone window, with the real
 * screens, presenters, shell and skin. Only the wire ([HttpTransport], answering by path) and the vault are
 * fakes; the bound [Analytics] is a recorder, reached only through what `StapelAppContent` provides.
 */
@OptIn(ExperimentalTestApi::class)
class AssembledEventsTest {
    private class Recorder : Analytics {
        val tracked = mutableListOf<Pair<String, Map<String, String>>>()
        override fun track(event: String, props: Map<String, String>) { synchronized(tracked) { tracked += event to props } }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    private class Backend : HttpTransport {
        val paths = mutableListOf<String>()
        override suspend fun send(request: WireRequest): WireOutcome {
            val path = "/" + request.url.substringAfter("://").substringAfter('/').substringBefore('?')
            synchronized(paths) { paths += "${request.method} $path" }
            val body = ANSWERS["${request.method} $path"] ?: ANSWERS[path]
                ?: return WireOutcome.Response(404, JSON, """{"localizable_error":"error.404.not_found","params":{}}""".encodeToByteArray())
            return WireOutcome.Response(200, JSON, body.encodeToByteArray())
        }
        override fun close() {}
    }

    private fun app(backend: Backend, recorder: Recorder): StapelApp = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        bricks(AuthBrick(), ProfilesBrick())
        modules(cdnModule())
        overrides(module {
            single<HttpTransport> { backend }
            single<TokenVault> { InMemoryTokenVault() }
            single<Analytics> { recorder }
        })
        global(false)
    }

    /** A phone window: the layout reads the window's size, the content gets the same box. */
    @androidx.compose.runtime.Composable
    private fun Phone(content: @androidx.compose.runtime.Composable () -> Unit) {
        val phone = object : WindowInfo {
            override val isWindowFocused: Boolean get() = true
            override val containerSize: IntSize get() = IntSize(PHONE_W, PHONE_H)
        }
        CompositionLocalProvider(LocalWindowInfo provides phone) {
            Box(Modifier.size(PHONE_W.dp, PHONE_H.dp)) { content() }
        }
    }

    private fun ComposeUiTest.exists(m: SemanticsMatcher) = onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.await(tag: String) = waitUntil(timeoutMillis = 20_000) { exists(hasTestTag(tag)) }
    private fun ComposeUiTest.tap(tag: String) {
        await(tag)
        onNode(hasTestTag(tag), useUnmergedTree = true).performClick()
        waitForIdle()
    }

    /**
     * Signs in through the real sign-in screen, then walks the shell: a tab and back, a settings row, a
     * switch, a scroll (nothing), a swipe back, a pull to refresh, the bar's back button. The recorded list
     * is compared whole, so a duplicate anywhere (a spec armed twice through a wrapper, a swipe recorded by
     * both the host and the shell) fails it.
     */
    @Test
    fun theAssembledAppRecordsEachInteractionOnceWithItsProps() {
        runComposeUiTest {
            val backend = Backend()
            val recorder = Recorder()
            val app = app(backend, recorder)
            try {
                setContent { Phone { StapelAppContent(app) } }
                await(AuthTestTags.IDENTIFIER)
                onNode(hasTestTag(AuthTestTags.IDENTIFIER) and hasSetTextAction()).performTextInput("ada@example.com")
                tap(AuthTestTags.SEND_CODE)
                await(AuthTestTags.CODE_FIELD)
                onNode(hasTestTag(AuthTestTags.CODE_FIELD) and hasSetTextAction()).performTextInput("0000")
                waitUntil(timeoutMillis = 20_000) { !exists(hasTestTag(AuthTestTags.SIGN_IN)) }

                tap("stapel.shell.nav.profiles.connections")
                tap("stapel.shell.nav.profiles.settings")
                tap("profiles.section.profiles.language")
                tap("profiles.language.auto_translate")
                val scrolled = recorder.tracked.size
                onNode(hasTestTag("profiles.language")).performTouchInput { swipeUp() }
                waitForIdle()
                assertEquals(scrolled, recorder.tracked.size, "a scroll records nothing: ${recorder.tracked.drop(scrolled)}")
                onRoot().performTouchInput { swipeRight(startX = 2f, endX = 300f) }
                waitForIdle()
                tap("profiles.section.auth.security")
                await("auth.sessions")
                // A finger pulling the list down step by step, from its empty state.
                onAllNodes(hasText(app.strings.t("auth.sec.sessions.empty"), substring = true), useUnmergedTree = true)[0].performTouchInput {
                    down(center)
                    repeat(20) {
                        advanceEventTime(16)
                        moveBy(Offset(0f, 12f))
                    }
                    up()
                }
                waitForIdle()
                onNode(hasContentDescription(app.strings.t("shell.nav.back")), useUnmergedTree = true).performClick()
                waitForIdle()

                assertEquals(
                    listOf(
                        "auth.code.requested" to mapOf("method" to "email"),
                        "auth.code.submitted" to emptyMap(),
                        "shell.tab.selected" to mapOf("via" to "bar", "destination" to "profiles.connections"),
                        "shell.tab.selected" to mapOf("via" to "bar", "destination" to "profiles.settings"),
                        "profiles.section.opened" to mapOf("section" to "profiles.language"),
                        "profiles.auto_translate.toggled" to mapOf("checked" to "true"),
                        "shell.back.committed" to mapOf("via" to "swipe"),
                        "profiles.section.opened" to mapOf("section" to "auth.security"),
                        "auth.sessions.refreshed" to mapOf("via" to "pull"),
                        "shell.back.committed" to mapOf("via" to "button"),
                    ),
                    recorder.tracked.toList(),
                )
                // Every recorded event is declared, with declared props only.
                val declared = listOf(StapelUiEvents, ShellEvents, AuthUiEvents, ProfilesUiEvents).flatMap { it.events }.associateBy { it.name }
                for ((name, props) in recorder.tracked) {
                    val event = assertNotNull(declared[name], "$name is declared in a catalogue")
                    assertEquals(emptySet(), event.undeclared(props), "$name: undeclared props")
                }
                assertTrue(backend.paths.contains("PATCH /profiles/api/v1/me"), "the switch reached the backend: ${backend.paths}")
                assertEquals(2, backend.paths.count { it == "GET /auth/api/v1/sessions/" }, "the pull refreshed the sessions: ${backend.paths}")
            } finally {
                app.close()
            }
        }
    }

    private companion object {
        const val PHONE_W = 390
        const val PHONE_H = 844
        val JSON = listOf("Content-Type" to "application/json")
        val ACCESS = jwt("u-1")
        const val PROFILE = """
            {"user_id":"u-1","display_name":"Ada","theme":"system","avatar_source":"none","avatar":null,"avatar_image":null,
             "location_id":null,"location_display_name_narrow":"","location_display_name_broad":"",
             "app_language":{"code":"en","name":"English","flag":null},"understands":["en"],"use_device_language":false,
             "auto_detected_language":"en","auto_translate_content":false,"email_messages":true,"email_system":true,
             "push_messages":false,"push_system":true,"essential_cookies_accepted":true,"initial_setup_passed":true,
             "followers_count":0,"following_count":0,"created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z"}
        """
        val ANSWERS: Map<String, String> = mapOf(
            "/auth/api/v1/capabilities/" to """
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
            """.trimIndent(),
            "/auth/api/v1/email/request/" to """{"message":"sent","target":"a***@example.com"}""",
            "/auth/api/v1/email/verify/" to """
                {"status":"LOGGED_IN","tokens":{"refresh":"refresh-1","access":"$ACCESS"},
                 "user":{"id":"u-1","username":"ada","email":"ada@example.com","auth_type":"email","is_email_verified":true,
                  "is_phone_verified":false,"is_anonymous":false,"is_staff":false,"is_superuser":false,"oauth_provider":null,
                  "created_at":"2026-01-01T00:00:00Z","last_login":null,"contacts_to_confirm":[]}}
            """.trimIndent(),
            "/auth/api/v1/sessions/" to "[]",
            "/profiles/api/v1/me" to PROFILE,
            "/profiles/api/v1/languages/" to """[{"code":"en","name":"English","flag":null},{"code":"fr","name":"French","flag":null}]""",
        )

        fun jwt(userId: String): String {
            val enc = kotlin.io.encoding.Base64.UrlSafe.withPadding(kotlin.io.encoding.Base64.PaddingOption.ABSENT)
            return enc.encode("""{"alg":"none"}""".encodeToByteArray()) + "." +
                enc.encode("""{"user_id":"$userId","exp":4000000000}""".encodeToByteArray()) + ".sig"
        }
    }
}
