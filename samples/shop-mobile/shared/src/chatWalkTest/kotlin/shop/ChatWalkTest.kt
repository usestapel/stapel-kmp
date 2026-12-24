package shop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.io.Buffer
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.koin.dsl.module
import stapel.app.di.StapelApp
import stapel.auth.testing.awaitTag
import stapel.auth.testing.signInWithMockOtp
import stapel.chat.StapelChat
import stapel.chat.api.ChatApi
import stapel.chat.ui.ChatTestTags
import stapel.di.StapelQualifiers
import stapel.image.ImageSource
import stapel.image.compose.di.stapelImagesModule
import stapel.image.editor.ImageConfirmTags
import stapel.profiles.StapelProfiles
import stapel.profiles.model.ProfileUpdate
import stapel.result.StapelResult
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.shell.ShellTags
import stapel.ui.PickedImage
import stapel.ui.StapelImagePicker
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The generated app with the chat brick, walked by two people against the combined stand (auth +
 * profiles + cdn + chat, samples/shop-mobile/stand/stand.sh) at CHAT_WALK_BASE_URL: two whole apps side
 * by side (each its own Koin graph, session, realtime socket, shell), A and B sign in with the mock code
 * and name themselves through the profiles brick; A starts a direct conversation, both open it from the
 * chat tab (the row names the other person: profiles behind the chat's people seam), A's text arrives live
 * on B, B replies quoting it, A sends a picture through a fake picker source (the real upload queue,
 * Full HD downscale by stapel-image-codec, stapel-cdn on the stand) and B sees it and opens the media
 * viewer. Then A alone at tablet width: the list beside the thread. The skin is the build's: glass =
 * the floating island (narrower than the window), material = the docked bar (the window's width).
 * Screenshots in WALK_SHOTS_DIR. Compiled in only with `-Pstapel.walk.chatBaseUrl=<url>`; JVM and iOS
 * simulator.
 */
@OptIn(ExperimentalTestApi::class)
class ChatWalkTest {
    private var phoneWidth by mutableStateOf(390.dp)
    private var showB by mutableStateOf(false)

    @Test
    fun twoPeopleChatWithTextRepliesAndAPicture() = runComposeUiTest {
        val run = Random.nextLong(1_000_000_000L)
        val a = app()
        val b = app()
        try {
            setContent {
                Row {
                    Device(phoneWidth, A) { ShopApp(a, FakePicker) }
                    if (showB) Device(390.dp, B) { ShopApp(b, FakePicker) }
                }
            }
            signInWithMockOtp("chat-a+$run@example.com")
            awaitTag("shop.home")
            assertSkinMounted(A, phoneWidth)
            shot("01-home-$SHOP_SKIN")
            showB = true
            waitForIdle()
            signInWithMockOtp("chat-b+$run@example.com")
            waitUntil(timeoutMillis = 20_000) { exists(hasTestTag("shop.home") and inSide(B)) }

            val nameA = "Ana Walk $run"
            val nameB = "Bea Walk $run"
            rename(a, nameA)
            rename(b, nameB)
            val idB = checkNotNull(b.koin.get<StapelChat>().viewer) { "B has no account id" }
            val idA = checkNotNull(a.koin.get<StapelChat>().viewer) { "A has no account id" }
            val conversation = call(a) {
                a.koin.get<StapelChat>().openDirect(idB)
            }
            assertEquals(conversation.id, call(b) { b.koin.get<StapelChat>().openDirect(idA) }.id, "one conversation for the two of them")

            // Both open the chat tab; the row is named by the profiles brick, never an id.
            openChatTab(A, a)
            openChatTab(B, b)
            val rowTag = ChatTestTags.row(conversation.id)
            waitUntil(timeoutMillis = 20_000) { exists(hasTestTag(rowTag) and inSide(A)) }
            waitUntil(timeoutMillis = 20_000) { exists(hasText(nameB, substring = true) and inSide(A)) }
            shot("02-chat-list-$SHOP_SKIN")
            node(hasTestTag(rowTag) and inSide(A)).performClick()
            waitUntil(timeoutMillis = 20_000) { exists(hasTestTag(ChatTestTags.COMPOSER) and inSide(A)) }
            waitUntil(timeoutMillis = 20_000) { exists(hasTestTag(rowTag) and inSide(B)) }
            waitUntil(timeoutMillis = 20_000) { exists(hasText(nameA, substring = true) and inSide(B)) }
            node(hasTestTag(rowTag) and inSide(B)).performClick()
            waitUntil(timeoutMillis = 20_000) { exists(hasTestTag(ChatTestTags.COMPOSER) and inSide(B)) }
            assertTrue(exists(hasTestTag(ChatTestTags.MIC) and inSide(A)), "the voice button: a recorder is bound (stapel-audio-platform)")
            assertTrue(exists(hasTestTag(ChatTestTags.ATTACH) and inSide(A)), "the attach button: a picker and an uploader are bound")

            // A's text arrives live on B.
            val hello = "Hello from A $run"
            type(A, hello)
            node(hasTestTag(ChatTestTags.SEND) and inSide(A)).performClick()
            waitUntil(timeoutMillis = 30_000) { exists(hasText(hello) and inSide(B)) }

            // B replies to it (long press → Reply); the quote travels with the reply.
            node(hasText(hello) and inSide(B)).performTouchInput { longClick() }
            waitUntil(timeoutMillis = 10_000) { exists(hasTestTag(ChatTestTags.MENU_REPLY)) }
            node(hasTestTag(ChatTestTags.MENU_REPLY)).performClick()
            waitUntil(timeoutMillis = 10_000) { exists(hasTestTag(ChatTestTags.REPLY_STRIP) and inSide(B)) }
            val reply = "Reply from B $run"
            type(B, reply)
            node(hasTestTag(ChatTestTags.SEND) and inSide(B)).performClick()
            waitUntil(timeoutMillis = 30_000) { exists(hasText(reply) and inSide(A)) }
            val replyOnA = call(a) { a.koin.get<ChatApi>().listConversationsMessages(conversation.id) }.items.single { it.body == reply }
            assertTrue(replyOnA.replyTo != null, "the reply quotes A's message on the server")
            waitUntil(timeoutMillis = 10_000) { exists(hasTestTag(ChatTestTags.quote(replyOnA.id)) and inSide(A)) }
            shot("03-thread-text-$SHOP_SKIN")

            // A picture through the picker: the preview, "Send", the upload queue, the cdn; B sees it.
            node(hasTestTag(ChatTestTags.ATTACH) and inSide(A)).performClick()
            waitUntil(timeoutMillis = 20_000) { exists(hasTestTag(ImageConfirmTags.PRIMARY)) }
            shot("04-picture-preview-$SHOP_SKIN")
            node(hasTestTag(ImageConfirmTags.PRIMARY)).performClick()
            var pictureMessage: stapel.chat.api.model.MessageResponse? = null
            waitUntil(timeoutMillis = 60_000) {
                pictureMessage = runCatchingCall(a) { a.koin.get<ChatApi>().listConversationsMessages(conversation.id) }
                    ?.items?.firstOrNull { m -> m.attachments.orEmpty().any { it.type == "image" } }
                pictureMessage != null
            }
            val message = checkNotNull(pictureMessage)
            val stored = message.attachments.orEmpty().first { it.type == "image" }
            val longEdge = maxOf(stored.width ?: 0, stored.height ?: 0)
            assertTrue(longEdge in 1..1920, "downscaled to Full HD before upload: ${stored.width}x${stored.height} from ${SOURCE_W}x$SOURCE_H")
            assertTrue(stored.href != null || !stored.key.isNullOrEmpty(), "stored on the cdn: $stored")
            val pictureTag = ChatTestTags.picture(message.id)
            waitUntil(timeoutMillis = 30_000) { exists(hasTestTag(pictureTag) and inSide(B)) }
            shot("05-thread-picture-$SHOP_SKIN")
            node(hasTestTag(pictureTag) and inSide(B)).performClick()
            waitUntil(timeoutMillis = 10_000) { exists(hasTestTag(ChatTestTags.VIEWER)) }
            shot("06-media-viewer-$SHOP_SKIN")

            // A alone at tablet width: the conversations tab puts the list beside the open thread.
            showB = false
            phoneWidth = 1024.dp
            waitForIdle()
            waitUntil(timeoutMillis = 20_000) { exists(hasTestTag(ChatTestTags.LIST) and inSide(A)) && exists(hasTestTag(ChatTestTags.THREAD) and inSide(A)) }
            val list = node(hasTestTag(ChatTestTags.LIST) and inSide(A)).getBoundsInRoot()
            val thread = node(hasTestTag(ChatTestTags.THREAD) and inSide(A)).getBoundsInRoot()
            assertTrue(list.right <= thread.left, "two panes: the list ($list) beside the thread ($thread)")
            shot("07-two-panes-$SHOP_SKIN")
        } finally {
            a.close()
            b.close()
        }
    }

    /**
     * One device's window inside the test window: the box and the window size every window-sized decision
     * reads (`LocalWindowInfo`: stapel-ui's layout class picks bar vs rail from it, not from the constraints)
     * and its own view-model store.
     */
    @Composable
    private fun Device(width: Dp, tag: String, content: @Composable () -> Unit) {
        val outer = LocalWindowInfo.current
        val density = LocalDensity.current
        val window = remember(outer, width, density) {
            object : WindowInfo by outer {
                override val containerSize: IntSize
                    get() = IntSize(with(density) { width.roundToPx() }, outer.containerSize.height)
            }
        }
        // Its own view-model store: the navigation host keys its entries' stores by entry id under the
        // window's owner, so two apps in one window would share their presenters.
        val store = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
        CompositionLocalProvider(LocalWindowInfo provides window, LocalViewModelStoreOwner provides store) {
            Box(Modifier.width(width).fillMaxHeight().testTag(tag)) { content() }
        }
    }

    private fun app(): StapelApp = createShopApp(testPlatformContext(), testTarget, CHAT_WALK_BASE_URL) {
        overrides(module { single<TokenVault> { InMemoryTokenVault() } })
        overrides(stapelImagesModule { diskCache(null) })
        global(false)
    }

    /** Glass: the navigation is the floating island, narrower than the window; Material: the docked bar. */
    private fun ComposeUiTest.assertSkinMounted(side: String, width: Dp) {
        val bar = node(hasTestTag(ShellTags.BottomBar) and inSide(side)).getBoundsInRoot()
        val windowWidth = width
        when (SHOP_SKIN) {
            ShopSkin.Glass -> assertTrue(bar.right - bar.left < windowWidth - 24.dp, "glass: the island ($bar) is narrower than the window ($windowWidth)")
            ShopSkin.Material -> assertEquals(windowWidth.value, (bar.right - bar.left).value, 1f, "material: the bar is docked across the window ($bar)")
        }
    }

    private fun ComposeUiTest.openChatTab(side: String, app: StapelApp) {
        // The destination's label in the app's current language (the device's: the walk does not pin one).
        val tab = hasText(app.strings.t("chat.nav.conversations")) and inSide(side)
        waitUntil(timeoutMillis = 10_000) { exists(tab) }
        node(tab).performClick()
        waitUntil(timeoutMillis = 20_000) { exists(hasTestTag(ChatTestTags.LIST) and inSide(side)) }
    }

    private fun ComposeUiTest.type(side: String, text: String) {
        node(hasTestTag(ChatTestTags.COMPOSER) and inSide(side) and hasSetTextAction(), orDescendant = true).performTextInput(text)
        waitForIdle()
    }

    private fun ComposeUiTest.rename(app: StapelApp, name: String) {
        call(app) { app.koin.get<StapelProfiles>().me.update(ProfileUpdate(displayName = name)) }
    }

    /** Runs [block] on [app]'s own scope (its dispatchers, not the test thread) and waits for its result. */
    private fun <T> ComposeUiTest.call(app: StapelApp, block: suspend () -> StapelResult<T, *>): T {
        val job = app.koin.get<CoroutineScope>(StapelQualifiers.AppScope).async { block() }
        waitUntil(timeoutMillis = 30_000) { job.isCompleted }
        @Suppress("OPT_IN_USAGE")
        return when (val r = job.getCompleted()) {
            is StapelResult.Ok -> r.value
            is StapelResult.Err -> fail("the stand refused: ${r.error}")
        }
    }

    private fun <T> ComposeUiTest.runCatchingCall(app: StapelApp, block: suspend () -> StapelResult<T, *>): T? = try {
        call(app, block)
    } catch (e: AssertionError) {
        null
    }

    private fun ComposeUiTest.exists(matcher: SemanticsMatcher): Boolean = onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.node(matcher: SemanticsMatcher, orDescendant: Boolean = false): SemanticsNodeInteraction {
        val all = onAllNodes(matcher, useUnmergedTree = !orDescendant)
        return all[0]
    }

    /** Writes the whole window as a PNG to WALK_SHOTS_DIR/<name>.png (the JVM and the iOS simulator test process). */
    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        val bitmap = onRoot().captureToImage().asSkiaBitmap()
        val png = Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.PNG) ?: return
        SystemFileSystem.createDirectories(Path(WALK_SHOTS_DIR))
        SystemFileSystem.sink(Path("$WALK_SHOTS_DIR/$name.png")).buffered().use { it.write(png.bytes) }
    }

    private companion object {
        const val A = "walk.a"
        const val B = "walk.b"
        const val SOURCE_W = 3000
        const val SOURCE_H = 2000

        fun inSide(side: String): SemanticsMatcher = hasAnyAncestor(hasTestTag(side))

        /** A 3000 × 2000 JPEG (a gradient with bands): large enough that the Full HD downscale must act. */
        val PICTURE: ByteArray by lazy {
            val surface = Surface.makeRasterN32Premul(SOURCE_W, SOURCE_H)
            val canvas = surface.canvas
            canvas.clear(Color.makeRGB(40, 90, 160))
            val paint = Paint()
            for (i in 0 until 20) {
                paint.color = Color.makeRGB(40 + i * 10, 200 - i * 6, 120)
                canvas.drawRect(Rect.makeXYWH(i * 150f, 0f, 150f, SOURCE_H.toFloat()), paint)
            }
            checkNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG, 90)).bytes
        }

        /** The walk's picker: answers one generated picture at once, no dialog. */
        val FakePicker: StapelImagePicker = object : StapelImagePicker {
            override val available: Boolean get() = true

            @Composable
            override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit {
                val latest by rememberUpdatedState(onPicked)
                return remember {
                    {
                        val bytes = PICTURE
                        latest(listOf(PickedImage(ImageSource("walk.jpg", "image/jpeg", bytes.size.toLong()) { Buffer().apply { write(bytes) } }, width = SOURCE_W, height = SOURCE_H)))
                    }
                }
            }
        }
    }
}
