package stapel.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import stapel.image.StapelImage
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.NavIcons
import stapel.navigation.NavPolicy
import stapel.navigation.PathCodec
import stapel.navigation.RouteAddress
import stapel.navigation.Route
import stapel.navigation.StapelNavigator
import stapel.navigation.compose.navContribution
import stapel.navigation.compose.rememberStapelNavigator
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.MEDIA_VIEWER_TAG
import stapel.ui.StapelInput
import stapel.ui.StapelMediaViewer
import stapel.ui.StapelPage
import stapel.ui.StapelTheme
import stapel.ui.skin.AvatarSpec
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import stapel.ui.testing.setStapelContent

@Serializable data object PhotosRoute : Route
@Serializable data class PhotoRoute(val n: Int) : Route

private val OVERLAY_HEIGHT = 700.dp

/** A tab root and a drilled screen that opens the media viewer, as the chat thread does. */
@OptIn(ExperimentalTestApi::class)
private class ViewerHarness(val test: ComposeUiTest) {
    var width by mutableStateOf(900.dp)
    var viewer by mutableStateOf(false)
    var closes = 0
    lateinit var navigator: StapelNavigator
    private var input: DirectNavigationEventInput? = null
    private val images = List(2) { StapelImage("cdn", "https://cdn.test/$it.jpg", aspect = 4.0 / 3.0) }
    private val contribution = navContribution("test:overlay-ui", "0") {
        destination<PhotosRoute>(id = "o.photos", path = "photos", labelKey = "o.photos", icon = NavIcons.Home, codec = PathCodec.constant(PhotosRoute), order = 1) {
            BasicText("photos", Modifier.testTag("photos"))
        }
        destination<PhotoRoute>(
            id = "o.photo", path = "/photo/:n", labelKey = "o.photo", icon = NavIcons.Apps,
            codec = PathCodec({ p, _ -> p["n"]?.toIntOrNull()?.let(::PhotoRoute) }, { RouteAddress(path = mapOf("n" to it.n.toString())) }),
            menuVisibleDefault = false,
        ) {
            StapelPage(title = "Photo", subtitle = "2 pictures", avatar = AvatarSpec("PH", "Photo owner", testTag = "photo.avatar"), scrollable = false) {
                Box(Modifier.size(10.dp).testTag("photo"))
                if (viewer) {
                    StapelMediaViewer(images, 0, onDismiss = { closes++; viewer = false })
                }
            }
        }
    }
    private val config = ShellConfig(
        contributions = listOf(contribution),
        slots = SlotPlan(emptyMap()),
        policy = NavPolicy(signIn = null),
        auth = NavAuthSource { MutableStateFlow(NavAuthState.Member) },
        label = { it },
    )

    fun start() {
        test.setStapelContent {
            val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
            if (input == null) input = DirectNavigationEventInput().also { dispatcher.addInput(it) }
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, width, StapelInput.Touch, 44.dp)) {
                Box(Modifier.size(width, OVERLAY_HEIGHT)) {
                    val n = rememberStapelNavigator(config.contributions, config.policy, config.auth)
                    navigator = n
                    StapelShell(n, config, windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0))
                }
            }
        }
        test.waitForIdle()
        test.runOnIdle { navigator.navigate(PhotoRoute(1)) }
        test.waitForIdle()
    }

    fun back() {
        test.runOnIdle {
            input!!.backStarted(NavigationEvent())
            input!!.backCompleted()
        }
        test.waitForIdle()
    }

    fun routes() = navigator.state.value.visible.map { it.route }
}

private fun near(expected: Dp, actual: Dp) = (expected - actual).value.let { it > -0.5f && it < 0.5f }

@OptIn(ExperimentalTestApi::class)
class ShellOverlayUiTest {
    @Test
    fun atTabletWidthTheViewerCoversTheListPaneTheRailAndTheTopBar() = runComposeUiTest {
        val h = ViewerHarness(this)
        h.start()
        val list = onNodeWithTag("photos").getUnclippedBoundsInRoot()
        val photo = onNodeWithTag("photo").getUnclippedBoundsInRoot()
        assertTrue(list.right <= photo.left, "two panes: the tab root beside the drilled screen")
        val rail = onNodeWithTag(ShellTags.Rail).getUnclippedBoundsInRoot()
        val bar = onNodeWithTag(ShellTags.ListTopBar).getUnclippedBoundsInRoot()
        h.viewer = true
        waitForIdle()
        val v = onNodeWithTag(MEDIA_VIEWER_TAG).getUnclippedBoundsInRoot()
        assertTrue(near(0.dp, v.left) && near(900.dp, v.right) && near(0.dp, v.top) && near(OVERLAY_HEIGHT, v.bottom), "the whole window: $v")
        assertTrue(v.left <= rail.left && v.left <= list.left && v.top <= bar.top, "over the rail ($rail), the list pane ($list) and the bar ($bar)")
    }

    @Test
    fun platformBackClosesTheViewerFirstAndOnlyTheViewer() = runComposeUiTest {
        val h = ViewerHarness(this)
        h.start()
        h.viewer = true
        waitForIdle()
        h.back()
        assertEquals(1, h.closes)
        assertTrue(onAllNodesWithTag(MEDIA_VIEWER_TAG).fetchSemanticsNodes().isEmpty(), "closed")
        assertEquals(PhotoRoute(1), h.routes().last(), "the screen under it stays")
        h.back()
        assertEquals(listOf<Route>(PhotosRoute), h.routes(), "then back acts on the stack")
    }

    @Test
    fun onAPhoneASwipeOverTheViewerDoesNotGoBack() = runComposeUiTest {
        val h = ViewerHarness(this)
        h.width = 390.dp
        h.start()
        h.viewer = true
        waitForIdle()
        onNodeWithTag("$MEDIA_VIEWER_TAG.back").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(20.dp.toPx(), 0f)) }
            up()
        }
        waitForIdle()
        assertEquals(PhotoRoute(1), h.routes().last(), "no swipe back under the viewer")
        assertTrue(onAllNodesWithTag(MEDIA_VIEWER_TAG).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun aHostedPageHandsItsSubtitleAndAvatarToTheShellsBar() = runComposeUiTest {
        val h = ViewerHarness(this)
        h.width = 390.dp
        h.start()
        onNodeWithTag(ShellTags.Title).assertExists()
        onNodeWithTag(ShellTags.Subtitle).assertExists()
        onNodeWithTag("photo.avatar").assertExists()
        val bar = onNodeWithTag(ShellTags.TopBar).getUnclippedBoundsInRoot()
        val avatar = onNodeWithTag("photo.avatar").getUnclippedBoundsInRoot()
        assertTrue(avatar.top >= bar.top && avatar.bottom <= bar.bottom, "the avatar is in the shell's bar")
    }
}
