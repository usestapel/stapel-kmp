package stapel.navigation.compose

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.isActive
import stapel.mvi.compose.LocalPresenterFactory
import stapel.navigation.CapabilityKey
import stapel.navigation.DeepLinkConfig
import stapel.navigation.ExternalUris
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.StapelNavigator
import stapel.navigation.WidthClass
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

private class TestStoreOwner : ViewModelStoreOwner {
    override val viewModelStore: ViewModelStore = ViewModelStore()
}

private class TestLifecycle : LifecycleOwner {
    val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    override val lifecycle: Lifecycle get() = registry
}

/**
 * Hosts the test app as an activity would: a retained ViewModelStore, a lifecycle that is
 * destroyed on configuration change, a saveable registry that is the only thing a new process gets,
 * and the platform back channel (navigationevent) — where Android back, the iOS edge-swipe
 * recognizer and desktop Esc all arrive.
 */
@OptIn(ExperimentalTestApi::class)
private class Harness(val test: ComposeUiTest, private val auth: NavAuthSource = NavAuthSource { memberAuth }) {
    val factory = RecordingFactory()
    var storeOwner = TestStoreOwner()
    private var lifecycle by mutableStateOf(test.runOnIdle { TestLifecycle() })
    private var registry by mutableStateOf(SaveableStateRegistry(null) { true })
    private var alive by mutableStateOf(true)
    var capabilities: Set<CapabilityKey> = emptySet()
    var width by mutableStateOf(WidthClass.Phone)
    var windowWidth by mutableStateOf(900.dp)
    var swipeBack by mutableStateOf(true)
    var rtl = false
    lateinit var navigator: StapelNavigator
    private var back: DirectNavigationEventInput? = null

    fun start(deepLinks: DeepLinkConfig? = null) {
        test.setContent {
            if (alive) {
                CompositionLocalProvider(
                    LocalSaveableStateRegistry provides registry,
                    LocalViewModelStoreOwner provides storeOwner,
                    LocalLifecycleOwner provides lifecycle,
                    LocalPresenterFactory provides factory,
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) { App(deepLinks) }
            }
        }
        test.waitForIdle()
    }

    @Composable
    private fun App(deepLinks: DeepLinkConfig?) {
        val n = rememberStapelNavigator(listOf(testContribution), testPolicy, auth, deepLinks)
        navigator = n
        val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
        if (back == null) back = DirectNavigationEventInput().also { dispatcher.addInput(it) }
        StapelNavHost(
            navigator = n,
            contributions = listOf(testContribution),
            capabilities = capabilities,
            unavailable = { d, missing -> BasicText("unavailable ${d.id} ${missing.joinToString()}", Modifier.testTag("unavailable")) },
            waiting = { BasicText("waiting", Modifier.testTag("waiting")) },
            width = width,
            detailPlaceholder = { BasicText("pick a message", Modifier.testTag("detail-placeholder")) },
            windowWidth = windowWidth,
            swipeBack = swipeBack,
        )
    }

    /** The platform back action, through the same dispatcher the platform inputs use. */
    fun systemBack() {
        test.runOnIdle {
            back!!.backStarted(NavigationEvent())
            back!!.backCompleted()
        }
        test.waitForIdle()
    }

    /** Configuration change: state saved, lifecycle destroyed, composition gone, ViewModelStore retained. */
    fun configurationChange() = recreate(keepStores = true)

    /** Process death: only the saveable registry's content survives. */
    fun processDeath() = recreate(keepStores = false)

    private fun recreate(keepStores: Boolean) {
        val saved = test.runOnIdle { registry.performSave() }
        test.runOnIdle { lifecycle.registry.currentState = Lifecycle.State.DESTROYED }
        alive = false
        test.waitForIdle()
        if (!keepStores) storeOwner = TestStoreOwner()
        registry = SaveableStateRegistry(saved) { true }
        lifecycle = test.runOnIdle { TestLifecycle() }
        back = null
        alive = true
        test.waitForIdle()
    }

    fun shows(tag: String) = test.onNodeWithTag(tag).assertIsDisplayed()

    /** A finger drag from the centre of [tag] by ([dx], [dy]) in ten steps, then lifted. */
    fun swipe(tag: String, dx: Dp, dy: Dp = 0.dp) {
        test.onNodeWithTag(tag).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(dx.toPx() / 10, dy.toPx() / 10)) }
            up()
        }
        test.waitForIdle()
    }

    fun open(route: stapel.navigation.Route) {
        test.runOnIdle { navigator.navigate(route) }
        test.waitForIdle()
    }

    fun routes(): List<stapel.navigation.Route> = navigator.state.value.visible.map { it.route }
}

@OptIn(ExperimentalTestApi::class)
class NavHostUiTest {
    @Test
    fun walksThreeDestinationsWithATabSwitchAndSystemBack() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.shows("screen-home")
        onNodeWithTag("open-7").performClick()
        waitForIdle()
        h.shows("screen-detail")
        onNodeWithTag("detail-count").performClick()
        onNodeWithTag("detail-count").assertTextEquals("detail:1")
        runOnIdle { h.navigator.selectTab(PROFILE) }
        waitForIdle()
        h.shows("screen-profile")
        h.shows("embed-action")
        runOnIdle { h.navigator.selectTab(HOME) }
        waitForIdle()
        h.shows("screen-detail")
        onNodeWithTag("detail-count").assertTextEquals("detail:1") // saveable state survived the tab switch
        h.systemBack()
        h.shows("screen-home")
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.navigator.state.value.visible.map { it.route })
        h.systemBack() // at the root: nothing to pop, the platform would close the app
        h.shows("screen-home")
    }

    @Test
    fun aPresenterSurvivesConfigurationChangeAndTabSwitchesAndIsClearedWhenItsEntryIsPopped() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        runOnIdle { h.navigator.navigate(DetailRoute("9")) }
        waitForIdle()
        val p = h.factory.created.single()
        h.configurationChange()
        h.shows("screen-detail")
        assertSame(p, h.factory.created.single(), "retained across the configuration change")
        runOnIdle { h.navigator.selectTab(PROFILE) }
        waitForIdle()
        runOnIdle { h.navigator.selectTab(HOME) }
        waitForIdle()
        assertEquals(1, h.factory.created.size, "retained while its entry sits in another tab")
        assertTrue(p.context.scope.isActive)
        h.systemBack()
        waitUntil { !p.context.scope.isActive }
        assertFalse(p.context.scope.isActive, "cleared once the entry left every stack")
    }

    @Test
    fun aResultReachesTheDestinationBelowOnce() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        runOnIdle { h.navigator.navigate(DetailRoute("1")) }
        waitForIdle()
        runOnIdle { h.navigator.navigate(PickerRoute) }
        waitForIdle()
        onNodeWithTag("pick-blue").performClick()
        waitForIdle()
        onNodeWithTag("picked").assertTextEquals("picked blue")
    }

    @Test
    fun dialogAndSheetOverlaysAppearAndPopWithBack() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        runOnIdle { h.navigator.navigate(ConfirmRoute) }
        waitForIdle()
        h.shows("dialog")
        h.shows("screen-home") // the screen underneath stays composed
        runOnIdle { h.navigator.back() }
        waitForIdle()
        onNodeWithTag("dialog").assertDoesNotExistCompat()
        runOnIdle { h.navigator.navigate(FilterRoute) }
        waitForIdle()
        h.shows("sheet")
        h.shows("screen-home")
        h.systemBack()
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.navigator.state.value.visible.map { it.route }, "back popped the sheet")
        onNodeWithTag("sheet").assertDoesNotExistCompat()
    }

    @Test
    fun theStackAndEntryStateSurviveProcessDeath() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        runOnIdle { h.navigator.navigate(DetailRoute("5")) }
        waitForIdle()
        onNodeWithTag("detail-count").performClick()
        onNodeWithTag("detail-count").performClick()
        h.processDeath()
        h.shows("screen-detail")
        onNodeWithTag("screen-detail").assertTextEquals("detail 5")
        onNodeWithTag("detail-count").assertTextEquals("detail:2")
        assertEquals(2, h.factory.created.size, "a new process builds a new presenter")
        h.systemBack()
        h.shows("screen-home")
    }

    @Test
    fun aMissingCapabilityIsNamedNotBlank() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        runOnIdle { h.navigator.navigate(CameraRoute) }
        waitForIdle()
        onNodeWithTag("unavailable").assertTextEquals("unavailable t.camera camera")
    }

    @Test
    fun theWaitScreenShowsUntilAuthResolves() = runComposeUiTest {
        val auth = MutableStateFlow(NavAuthState.Unresolved)
        val h = Harness(this, NavAuthSource { auth })
        h.start()
        h.shows("waiting")
        auth.value = NavAuthState.Member
        waitForIdle()
        h.shows("screen-home")
    }

    @Test
    fun aMultiStepScreenConsumesBackForItsOwnSteps() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        runOnIdle { h.navigator.navigate(WizardRoute) }
        waitForIdle()
        onNodeWithTag("wizard").performClick()
        onNodeWithTag("wizard").assertTextEquals("step 2")
        h.systemBack()
        onNodeWithTag("wizard").assertTextEquals("step 1")
        h.systemBack()
        h.shows("screen-home")
    }

    @Test
    fun aContainerRootShowsItsChildrenAsASection() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        runOnIdle { h.navigator.selectTab(stapel.navigation.DestinationId("account.root")) }
        waitForIdle()
        onNodeWithText("t.privacy.label").performClick()
        waitForIdle()
        h.shows("screen-privacy")
    }

    @Test
    fun anExternalUriOpensItsStackInsideTheTab() = runComposeUiTest {
        val h = Harness(this)
        h.start(DeepLinkConfig(schemes = setOf("demo"), hosts = setOf("demo.example")))
        runOnIdle { h.navigator.selectTab(PROFILE) }
        waitForIdle()
        ExternalUris.offer("https://demo.example/app/home/d/42")
        waitUntil { h.navigator.state.value.top?.route == DetailRoute("42") }
        h.shows("screen-detail")
        assertEquals(HOME, h.navigator.state.value.selectedTab)
        h.systemBack()
        h.shows("screen-home")
    }
}

@OptIn(ExperimentalTestApi::class)
class FlowAndPaneUiTest {
    @Test
    fun finishingAFlowClearsItsSharedPresenterOnceReleasesItsStateAndDeliversTheResult() = runComposeUiTest {
        presenterClears.clear()
        val h = Harness(this)
        h.start()
        runOnIdle { h.navigator.navigate(DetailRoute("3")) }
        waitForIdle()
        runOnIdle { h.navigator.navigate(OrderCartRoute) }
        waitForIdle()
        onNodeWithTag("cart-count").performClick()
        onNodeWithTag("cart-count").assertTextEquals("cart:1")
        runOnIdle { h.navigator.navigate(OrderPayRoute) }
        waitForIdle()
        val order = h.factory.created.filter { it.id == "order" }
        assertEquals(1, order.size, "both steps of the flow share one presenter")
        onNodeWithTag("order-pay").performClick()
        waitForIdle()
        h.shows("screen-detail")
        onNodeWithTag("picked").assertTextEquals("picked order 42")
        waitUntil { presenterClears["order"] == 1 }
        assertFalse(order.single().context.scope.isActive)
        assertEquals(1, presenterClears["order"], "cleared exactly once")
        assertEquals(null, presenterClears["3"], "the screen that started the flow keeps its presenter")
        runOnIdle { h.navigator.navigate(OrderCartRoute) }
        waitForIdle()
        onNodeWithTag("cart-count").assertTextEquals("cart:0") // entry state released with the flow
        assertEquals(2, h.factory.created.count { it.id == "order" }, "re-entering builds a fresh presenter")
        assertEquals(1, presenterClears["order"])
    }

    @Test
    fun aPhoneShowsListAndDetailOneAtATime() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        runOnIdle { h.navigator.navigate(MailRoute) }
        waitForIdle()
        onNodeWithTag("open-m1").performClick()
        waitForIdle()
        h.shows("mail-item")
        onNodeWithTag("mail-list").assertDoesNotExist()
        h.systemBack()
        h.shows("mail-list")
        onNodeWithTag("detail-placeholder").assertDoesNotExist()
    }

    @Test
    fun aWideWindowShowsListBesideDetailWithTheSameBackBehaviour() = runComposeUiTest {
        val h = Harness(this)
        h.width = WidthClass.Tablet
        h.start()
        runOnIdle { h.navigator.navigate(MailRoute) }
        waitForIdle()
        h.shows("mail-list")
        h.shows("detail-placeholder")
        onNodeWithTag("open-m1").performClick()
        waitForIdle()
        h.shows("mail-list")
        h.shows("mail-item")
        onNodeWithTag("detail-placeholder").assertDoesNotExist()
        h.systemBack()
        h.shows("mail-list")
        h.shows("detail-placeholder")
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute, MailRoute), h.navigator.state.value.visible.map { it.route })
        h.systemBack()
        h.shows("screen-home")
    }

    @Test
    fun entryStateSurvivesAWindowSizeChangeBothWays() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        runOnIdle { h.navigator.navigate(MailRoute) }
        waitForIdle()
        onNodeWithTag("list-count").performClick()
        onNodeWithTag("open-m1").performClick()
        waitForIdle()
        onNodeWithTag("item-count").performClick()
        onNodeWithTag("item-count").performClick()
        val navigator = h.navigator
        h.width = WidthClass.Desktop
        waitForIdle()
        assertSame(navigator, h.navigator, "a recomposition of the caller keeps the navigator")
        onNodeWithTag("list-count").assertTextEquals("list:1")
        onNodeWithTag("item-count").assertTextEquals("item:2")
        h.width = WidthClass.Phone
        waitForIdle()
        onNodeWithTag("item-count").assertTextEquals("item:2")
        h.systemBack()
        onNodeWithTag("list-count").assertTextEquals("list:1")
    }

    @Test
    fun aDeepLinkFillsBothPanesOnAWideWindow() = runComposeUiTest {
        val h = Harness(this)
        h.width = WidthClass.Tablet
        h.start(DeepLinkConfig(schemes = setOf("demo"), hosts = setOf("demo.example")))
        ExternalUris.offer("demo://app/mail/m/m7")
        waitUntil { h.navigator.state.value.top?.route == MailItemRoute("m7") }
        h.shows("mail-list")
        onNodeWithTag("mail-item").assertTextEquals("mail m7")
        h.systemBack()
        h.shows("detail-placeholder")
    }

    @Test
    fun aDrilledScreenOpensInTheDetailPaneBesideTheTabWithTheListPaneAtItsFixedWidth() = runComposeUiTest {
        val h = Harness(this)
        h.width = WidthClass.Tablet
        h.start()
        h.shows("detail-placeholder")
        h.open(DetailRoute("7"))
        h.shows("screen-home")
        h.shows("screen-detail")
        val home = onNodeWithTag("screen-home").getUnclippedBoundsInRoot()
        val detail = onNodeWithTag("screen-detail").getUnclippedBoundsInRoot()
        assertTrue(home.right <= detail.left, "the tab beside the drilled screen")
        assertEquals(350.dp, detail.left, "list pane 350 dp up to a 1100 dp window")
        h.windowWidth = 1101.dp
        waitForIdle()
        assertEquals(450.dp, onNodeWithTag("screen-detail").getUnclippedBoundsInRoot().left, "450 dp above 1100")
        h.windowWidth = 1100.dp
        waitForIdle()
        assertEquals(350.dp, onNodeWithTag("screen-detail").getUnclippedBoundsInRoot().left)
    }

    @Test
    fun theListKnowsWhatIsOpenBesideIt() = runComposeUiTest {
        val h = Harness(this)
        h.width = WidthClass.Tablet
        h.start()
        onNodeWithTag("home-selected").assertTextEquals("selected null")
        h.open(DetailRoute("7"))
        onNodeWithTag("home-selected").assertTextEquals("selected ${DetailRoute("7")}")
        h.systemBack()
        onNodeWithTag("home-selected").assertTextEquals("selected null")
        h.shows("detail-placeholder")
    }

    @Test
    fun crossingTheBreakpointRepeatedlyKeepsTheOpenScreenItsPresenterAndItsPlainRememberedState() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(DetailRoute("7"))
        onNodeWithTag("detail-count").performClick()
        val born = onNodeWithTag("detail-born").fetchText()
        val presenter = h.factory.created.single()
        val stack = h.navigator.state.value
        repeat(6) { i ->
            h.width = if (i % 2 == 0) WidthClass.Tablet else WidthClass.Phone
            waitForIdle()
            h.shows("screen-detail")
            if (h.width == WidthClass.Tablet) h.shows("screen-home") else onNodeWithTag("screen-home").assertDoesNotExist()
            onNodeWithTag("detail-count").assertTextEquals("detail:1")
            onNodeWithTag("detail-born").assertTextEquals(born)
        }
        assertSame(presenter, h.factory.created.single(), "one presenter through every flip")
        assertSame(stack, h.navigator.state.value, "a flip changes no navigation state")
    }

    @Test
    fun aSwipeFromAnywhereGoesBackOnAPhone() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(DetailRoute("7"))
        h.swipe("screen-detail", 60.dp)
        assertEquals(listOf(HomeRoute, DetailRoute("7")), h.routes(), "below the 96 dp trigger")
        h.swipe("screen-detail", -140.dp)
        assertEquals(listOf(HomeRoute, DetailRoute("7")), h.routes(), "the other direction is not back")
        h.swipe("screen-detail", 120.dp, 100.dp)
        assertEquals(listOf(HomeRoute, DetailRoute("7")), h.routes(), "not clearly horizontal")
        h.swipe("screen-detail", 120.dp)
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.routes())
        h.shows("screen-home")
    }

    @Test
    fun theBackGestureIsNoScreensAndTwoSwipesCloseTwo() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(DetailRoute("7"))
        h.open(DetailRoute("8"))
        h.swipe("screen-detail", 120.dp)
        h.swipe("screen-detail", 120.dp)
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.routes())
    }

    @Test
    fun aChildThatConsumesTheDragWinsOverTheSwipe() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(DetailRoute("7"))
        replyDrag = 0f
        h.swipe("reply-row", 140.dp)
        assertTrue(replyDrag > 0f, "the row got its drag")
        assertEquals(listOf(HomeRoute, DetailRoute("7")), h.routes(), "and the screen stayed")
    }

    @Test
    fun theSwipeMirrorsInRtl() = runComposeUiTest {
        val h = Harness(this)
        h.rtl = true
        h.start()
        h.open(DetailRoute("7"))
        h.swipe("screen-detail", 120.dp)
        assertEquals(listOf(HomeRoute, DetailRoute("7")), h.routes(), "left to right is forward in RTL")
        h.swipe("screen-detail", -120.dp)
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.routes())
    }

    @Test
    fun inTwoPanesOpeningAnotherItemReplacesTheDetailInPlace() = runComposeUiTest {
        val h = Harness(this)
        h.width = WidthClass.Tablet
        h.start()
        h.open(DetailRoute("1"))
        onNodeWithTag("screen-detail").assertTextEquals("detail 1")
        h.open(DetailRoute("2"))
        onNodeWithTag("screen-detail").assertTextEquals("detail 2")
        assertEquals(listOf(HomeRoute, DetailRoute("2")), h.routes(), "replaced, not stacked")
        h.open(DetailRoute("3"))
        h.open(DetailRoute("4"))
        assertEquals(listOf(HomeRoute, DetailRoute("4")), h.routes())
        h.systemBack()
        onNodeWithTag("detail-placeholder").assertExists()
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.routes())
        h.open(DetailRoute("5"))
        onNodeWithTag("screen-detail").assertTextEquals("detail 5")
    }

    @Test
    fun inTwoPanesALinkInTheDetailStacksThereAndARowReplacesTheChain() = runComposeUiTest {
        val h = Harness(this)
        h.width = WidthClass.Tablet
        h.start()
        h.open(MailRoute)
        onNodeWithTag("open-m1").performClick()
        waitForIdle()
        onNodeWithTag("item-count").performClick()
        onNodeWithTag("mail-next").performClick()
        waitForIdle()
        onNodeWithTag("mail-item").assertTextEquals("mail m1+")
        onNodeWithTag("mail-related").performClick() // through LocalNavigator: the same screen asks
        waitForIdle()
        onNodeWithTag("mail-item").assertTextEquals("mail m1+~")
        h.shows("mail-list")
        h.systemBack()
        h.systemBack()
        onNodeWithTag("mail-item").assertTextEquals("mail m1")
        onNodeWithTag("item-count").assertTextEquals("item:1")
        onNodeWithTag("mail-next").performClick()
        waitForIdle()
        onNodeWithTag("open-m1").performClick()
        waitForIdle()
        assertEquals(listOf(HomeRoute, MailRoute, MailItemRoute("m1")), h.routes())
    }

    @Test
    fun aPageSlotEmbedAsksAsTheScreenThatHostsIt() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.select(PROFILE)
        onNodeWithTag("embed-action").performClick()
        waitForIdle()
        assertEquals(listOf(ProfileRoute, PickerRoute), h.routes())
        val embed = checkNotNull(embedNavigator)
        // The second of two fast taps, one on a row and one on the embed: the page is no longer in front.
        runOnIdle { embed.navigate(DetailRoute("late")) }
        runOnIdle { embed.replace(DetailRoute("late")) }
        assertEquals(listOf(ProfileRoute, PickerRoute), h.routes())
    }

    @Test
    fun aScreenCanPushAsNoScreenAndItsBackStopsOnceItHasLeft() = runComposeUiTest {
        val h = Harness(this)
        h.width = WidthClass.Tablet
        h.start()
        h.open(MailRoute)
        onNodeWithTag("open-m1").performClick()
        waitForIdle()
        onNodeWithTag("mail-regardless").performClick()
        waitForIdle()
        assertEquals(listOf(HomeRoute, MailRoute, MailItemRoute("m1!")), h.routes(), "lands as a push with no origin")
        onNodeWithTag("mail-next").performClick()
        waitForIdle()
        onNodeWithTag("mail-back").performClick()
        waitForIdle()
        assertEquals(listOf(HomeRoute, MailRoute, MailItemRoute("m1!")), h.routes())
        // Platform back is nobody's screen: two in a row close two.
        onNodeWithTag("mail-next").performClick()
        waitForIdle()
        h.systemBack()
        h.systemBack()
        assertEquals(listOf(HomeRoute, MailRoute), h.routes())
    }

    @Test
    fun theSwipeIsPhoneOnlyAndCanBeTurnedOff() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        // Built on a phone (two panes would keep one screen in the detail pane), then widened.
        h.open(DetailRoute("7"))
        h.open(PickerRoute)
        h.width = WidthClass.Tablet
        waitForIdle()
        h.swipe("pick-blue", 120.dp)
        assertEquals(listOf(HomeRoute, DetailRoute("7"), PickerRoute), h.routes(), "two panes: no swipe back")
        h.width = WidthClass.Phone
        h.swipeBack = false
        waitForIdle()
        h.swipe("pick-blue", 120.dp)
        assertEquals(listOf(HomeRoute, DetailRoute("7"), PickerRoute), h.routes(), "turned off on the host")
        h.swipeBack = true
        waitForIdle()
        h.swipe("pick-blue", 120.dp)
        assertEquals(listOf(HomeRoute, DetailRoute("7")), h.routes())
    }

    @Test
    fun theSwipeGoesThroughThePlatformBackChannel() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(WizardRoute)
        onNodeWithTag("wizard").performClick()
        onNodeWithTag("wizard").assertTextEquals("step 2")
        h.swipe("wizard", 120.dp)
        onNodeWithTag("wizard").assertTextEquals("step 1") // the screen's NavBackInterceptor took it, as it takes platform back
        h.swipe("wizard", 120.dp)
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.routes())
    }

    @Test
    fun aScreenOptsOutOfTheSwipe() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(CanvasRoute)
        h.swipe("canvas", 120.dp)
        assertEquals(listOf(HomeRoute, CanvasRoute), h.routes())
        h.systemBack()
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.routes(), "platform back is unaffected")
    }
}

@OptIn(ExperimentalTestApi::class)
private fun Harness.back() {
    test.runOnIdle { navigator.back() }
    test.waitForIdle()
}

@OptIn(ExperimentalTestApi::class)
private fun Harness.select(tab: stapel.navigation.DestinationId) {
    test.runOnIdle { navigator.selectTab(tab) }
    test.waitForIdle()
}

/** Away to the other tab and back again. */
@OptIn(ExperimentalTestApi::class)
private fun Harness.revisitHome() {
    select(PROFILE)
    shows("screen-profile")
    select(HOME)
    shows("screen-home")
}

/** Re-entering a tab and pushing again: the tab's content is drawn after every step. */
@OptIn(ExperimentalTestApi::class)
class TabRevisitUiTest {
    @Test
    fun theTabIsDrawnAfterPushBackTabSwitchPushBack() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(DetailRoute("7"))
        h.shows("screen-detail")
        h.back()
        h.shows("screen-home")
        h.revisitHome()
        h.open(DetailRoute("7"))
        h.shows("screen-detail")
        h.back()
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.routes())
        h.shows("screen-home")
    }

    @Test
    fun theListPaneIsDrawnAfterTheSameSequenceOnAWideWindow() = runComposeUiTest {
        val h = Harness(this)
        h.width = WidthClass.Tablet
        h.start()
        h.open(DetailRoute("7"))
        h.back()
        h.revisitHome()
        h.open(DetailRoute("7"))
        h.shows("screen-home")
        h.shows("screen-detail")
        h.back()
        h.shows("screen-home")
        h.shows("detail-placeholder")
    }

    @Test
    fun poppingToTheRootFromTwoLevelsDeepShowsTheRoot() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        repeat(2) {
            h.open(DetailRoute("7"))
            h.open(PickerRoute)
            h.select(HOME)
            assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.routes())
            h.shows("screen-home")
        }
    }

    @Test
    fun pushBackPushBackOnOneTab() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        repeat(3) {
            h.open(DetailRoute("7"))
            h.shows("screen-detail")
            h.back()
            h.shows("screen-home")
        }
    }

    @Test
    fun aPushedScreenWaitsInItsTabAndBackLeavesTheRoot() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(DetailRoute("7"))
        h.select(PROFILE)
        h.shows("screen-profile")
        h.select(HOME)
        h.shows("screen-detail")
        h.back()
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.routes())
        h.shows("screen-home")
    }

    @Test
    fun twoDifferentPushedRoutesAcrossATabSwitch() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(DetailRoute("7"))
        h.back()
        h.revisitHome()
        h.open(PickerRoute)
        h.shows("pick-blue")
        h.back()
        h.shows("screen-home")
        h.revisitHome()
        h.open(DetailRoute("7"))
        h.open(PickerRoute)
        h.back()
        h.shows("screen-detail")
        h.back()
        h.shows("screen-home")
    }

    @Test
    fun theSameRouteWithOtherArgumentsAfterATabSwitch() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(DetailRoute("7"))
        h.back()
        h.revisitHome()
        h.open(DetailRoute("8"))
        onNodeWithTag("screen-detail").assertTextEquals("detail 8")
        h.back()
        h.shows("screen-home")
        h.open(DetailRoute("7"))
        h.select(PROFILE)
        h.select(HOME)
        h.open(DetailRoute("8"))
        onNodeWithTag("screen-detail").assertTextEquals("detail 8")
        h.back()
        onNodeWithTag("screen-detail").assertTextEquals("detail 7")
        h.back()
        h.shows("screen-home")
    }

    @Test
    fun reselectingTheCurrentTabPopsToItsRootAfterARevisit() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(DetailRoute("7"))
        h.back()
        h.revisitHome()
        h.open(DetailRoute("7"))
        h.open(PickerRoute)
        h.select(HOME)
        assertEquals(listOf<stapel.navigation.Route>(HomeRoute), h.routes())
        h.shows("screen-home")
    }

    @Test
    fun theTabRootKeepsItsStateThroughTheWholeSequence() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        onNodeWithTag("home-count").performClick()
        h.open(DetailRoute("7"))
        h.back()
        h.revisitHome()
        onNodeWithTag("home-count").assertTextEquals("home:1")
        h.open(DetailRoute("7"))
        h.back()
        onNodeWithTag("home-count").assertTextEquals("home:1")
    }

    @Test
    fun aPoppedEntryIsNotResurrectedByARepush() = runComposeUiTest {
        val h = Harness(this)
        h.start()
        h.open(DetailRoute("7"))
        onNodeWithTag("detail-count").performClick()
        val born = onNodeWithTag("detail-born").fetchText()
        h.back()
        h.revisitHome()
        h.open(DetailRoute("7"))
        onNodeWithTag("detail-count").assertTextEquals("detail:0")
        assertTrue(onNodeWithTag("detail-born").fetchText() != born, "a fresh entry")
        h.back()
        h.shows("screen-home")
    }
}

@OptIn(ExperimentalTestApi::class)
private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertDoesNotExistCompat() = assertDoesNotExist()

private fun androidx.compose.ui.test.SemanticsNodeInteraction.fetchText(): String =
    fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text }
