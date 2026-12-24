package shop

import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.koin.dsl.module
import stapel.app.di.StapelApp
import stapel.auth.StapelAuth
import stapel.auth.api.AuthApi
import stapel.auth.session.AuthState
import stapel.auth.testing.AuthTags
import stapel.auth.testing.awaitTag
import stapel.auth.testing.signInWithMockOtp
import stapel.chat.ui.ChatTestTags
import stapel.di.StapelQualifiers
import stapel.image.compose.di.stapelImagesModule
import stapel.result.StapelResult
import stapel.session.SessionConfig
import stapel.session.SessionEvent
import stapel.session.SessionManager
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The expired-access walk on the whole app (graph, shell, real screens, real transport) against a stand whose
 * access tokens live a few seconds (CHAT_WALK_BASE_URL started as `SHOP_STAND_ACCESS_SECONDS=5 stand/stand.sh up`).
 * On a stand in its normal mode (the access token outlives [SHORT_ACCESS]) the walk prints
 * `walk.session SKIPPED <reason>` and passes without asserting: it never fails for the stand's mode. Proactive renewal is
 * off, so the app sends the expired token as a device with a late clock would: on an open screen the next call
 * must go `401 → token/refresh 200 → retry 200` with nothing on screen. Then the session is revoked on the
 * server (its refresh token blacklisted): the next call ends the session and the app shows sign-in.
 * Markers `walk.session <step>` on stdout line up with the stand's access log; screenshots in WALK_SHOTS_DIR.
 */
@OptIn(ExperimentalTestApi::class)
class SessionRefreshWalkTest {
    @Test
    fun anExpiredAccessIsRefreshedOnAnOpenScreenAndARevokedSessionLeadsToSignIn() = runComposeUiTest {
        val app = createShopApp(testPlatformContext(), testTarget, CHAT_WALK_BASE_URL) {
            overrides(module { single<TokenVault> { InMemoryTokenVault() } })
            overrides(stapelImagesModule { diskCache(null) })
            session(SessionConfig(proactiveRefreshWindow = Duration.ZERO))
            global(false)
        }
        val refreshed = mutableListOf<SessionEvent>()
        app.koin.get<CoroutineScope>(StapelQualifiers.AppScope).async { app.koin.get<SessionManager>().events.collect { refreshed += it } }
        try {
            setContent { ShopApp(app) }
            signInWithMockOtp("refresh-walk+${Random.nextLong(1_000_000_000L)}@example.com")
            awaitTag("shop.home")
            mark("signed-in")
            val expiry = accessExpiry(app)
            val left = expiry?.let { it - Clock.System.now() }
            if (left == null || left > SHORT_ACCESS) {
                println(
                    "walk.session SKIPPED the stand's access tokens live ${left ?: "an unknown time"}, not seconds: " +
                        "start it with SHOP_STAND_ACCESS_SECONDS=5 samples/shop-mobile/stand/stand.sh up",
                )
                return@runComposeUiTest
            }

            // Home stays open (no socket: the chat inbox socket renews its credential ahead of expiry, which
            // would refresh before any 401) until the access token has expired.
            shot("session-01-home")
            val before = refreshed.count { it == SessionEvent.Refreshed }
            Thread.sleep((expiry - Clock.System.now() + 2.seconds).inWholeMilliseconds.coerceAtLeast(0))
            mark("access-expired")
            // The chat tab's first list call carries the expired token: 401 → refresh → retry.
            openChatTab(app)
            waitUntil(timeoutMillis = 20_000) { refreshed.count { it == SessionEvent.Refreshed } > before }
            mark("refreshed")
            waitForIdle()
            assertNoErrorOnScreen(app)
            assertTrue(app.koin.get<StapelAuth>().session.state.value is AuthState.SignedIn, "still signed in")
            shot("session-02-after-refresh")

            // The server revokes this session (refresh token and live access tokens blacklisted).
            val current = call(app) { app.koin.get<AuthApi>().listSessions() }.single { it.isCurrent }
            call(app) { app.koin.get<AuthApi>().deleteSessionsBySessionId(current.id) }
            mark("revoked")
            openHome(app)
            openChatTab(app, expectList = false)
            awaitTag(AuthTags.SIGN_IN, timeoutMillis = 30_000)
            mark("sign-in-shown")
            val state = app.koin.get<StapelAuth>().session.state.value
            assertTrue(state is AuthState.SignedOut, "signed out: $state")
            println("walk.session state $state")
            shot("session-03-sign-in")
        } finally {
            app.close()
        }
    }

    private fun mark(step: String) = println("walk.session $step ${Clock.System.now()}")

    /** When the signed-in session's access token expires (its `exp`), read from the vault. */
    private fun ComposeUiTest.accessExpiry(app: StapelApp): Instant? {
        val read = app.koin.get<CoroutineScope>(StapelQualifiers.AppScope).async { app.koin.get<TokenVault>().read() }
        waitUntil(timeoutMillis = 10_000) { read.isCompleted }
        @Suppress("OPT_IN_USAGE")
        return (read.getCompleted() as? VaultRead.Present)?.session?.tokens?.accessExpiry
    }

    private companion object {
        /** Longer than this and the stand is not in short-token mode. */
        val SHORT_ACCESS = 60.seconds
    }

    private fun ComposeUiTest.openChatTab(app: StapelApp, expectList: Boolean = true) {
        val tab = hasText(app.strings.t("chat.nav.conversations"))
        if (!exists(tab)) return
        onAllNodes(tab, useUnmergedTree = true)[0].performClick()
        if (expectList) waitUntil(timeoutMillis = 20_000) { exists(hasTestTag(ChatTestTags.LIST)) }
    }

    private fun ComposeUiTest.openHome(app: StapelApp) {
        val tab = hasText(app.strings.t("shop.nav.home"))
        if (exists(tab)) onAllNodes(tab, useUnmergedTree = true)[0].performClick()
        waitForIdle()
    }

    /** No error surface of any kind: neither "check your connection" nor "sign in again" nor a retry button. */
    private fun ComposeUiTest.assertNoErrorOnScreen(app: StapelApp) {
        val forbidden = listOf(app.strings.t("stapel.ui.retry"), "connection", "соединени", "sign in again", "Войдите снова")
        for (text in forbidden) {
            assertTrue(!exists(hasText(text, substring = true, ignoreCase = true)), "error on screen: '$text'")
        }
    }

    private fun <T> ComposeUiTest.call(app: StapelApp, block: suspend () -> StapelResult<T, *>): T {
        val job = app.koin.get<CoroutineScope>(StapelQualifiers.AppScope).async { block() }
        waitUntil(timeoutMillis = 30_000) { job.isCompleted }
        @Suppress("OPT_IN_USAGE")
        return when (val r = job.getCompleted()) {
            is StapelResult.Ok -> r.value
            is StapelResult.Err -> fail("the stand refused: ${r.error}")
        }
    }

    private fun ComposeUiTest.exists(matcher: SemanticsMatcher): Boolean = onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        val png = Image.makeFromBitmap(onRoot().captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG) ?: return
        SystemFileSystem.createDirectories(Path(WALK_SHOTS_DIR))
        SystemFileSystem.sink(Path("$WALK_SHOTS_DIR/$name.png")).buffered().use { it.write(png.bytes) }
    }
}
