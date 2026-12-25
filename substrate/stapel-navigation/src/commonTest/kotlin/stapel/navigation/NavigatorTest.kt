@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import stapel.runtime.LogLevel
import stapel.runtime.StapelLogger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NavigatorTest {
    private fun TestScope.owned(): CoroutineScope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))

    private val links = DeepLinkResolver(testNav, DeepLinkConfig(setOf("demoapp"), setOf("demo.example")))

    @Test
    fun followsTheAuthSourceAndReportsRefusals() = runTest {
        val scope = owned()
        val auth = MutableStateFlow(NavAuthState.Unresolved)
        val n = StapelNavigator(testNav, redirectPolicy, { auth }, scope, links)
        assertTrue(n.state.value.visible.isEmpty())
        n.navigate(ThreadRoute("5"))
        assertEquals(GuardDecision.Wait, n.lastRefusal.value)
        auth.value = NavAuthState.Member
        advanceUntilIdle()
        assertEquals(ThreadRoute("5"), n.state.value.top?.route)
        assertNull(n.lastRefusal.value)
        auth.value = NavAuthState.Anonymous
        advanceUntilIdle()
        assertEquals(LoginRoute, n.state.value.top?.route)
        scope.cancel()
    }

    @Test
    fun navigateFollowsTheHostsLayout() = runTest {
        val scope = owned()
        val n = StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Member) }, scope)
        n.twoPane = true
        n.navigate(ThreadRoute("1"))
        n.navigate(ThreadRoute("2"))
        assertEquals(listOf<Route>(ThreadRoute("2")), n.state.value.panes(testNav, true).detail.map { it.route }, "two panes: replaced")
        n.twoPane = false
        n.navigate(ThreadRoute("3"))
        assertEquals(listOf<Route>(ThreadRoute("2"), ThreadRoute("3")), n.state.value.panes(testNav, true).detail.map { it.route }, "a phone: pushed")
        scope.cancel()
    }

    @Test
    fun backReportsWhetherItHandledTheEvent() = runTest {
        val scope = owned()
        val n = StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Member) }, scope)
        assertFalse(n.back(), "nothing to pop: the platform closes the app")
        n.navigate(ThreadRoute("1"))
        assertTrue(n.back())
        assertTrue(n.backTo(DestinationId("chat.inbox")).not(), "already there")
        scope.cancel()
    }

    @Test
    fun aDoubleTapOpensOneScreen() = runTest {
        val scope = owned()
        val n = StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Member) }, scope)
        n.navigate(ThreadRoute("1"))
        n.navigate(ThreadRoute("1"))
        assertTrue(n.back())
        assertEquals(listOf<Route>(InboxRoute), n.state.value.visibleRoutes(), "one back returns to the list")
        n.navigate(ThreadRoute("1"))
        n.navigate(ThreadRoute("1"), duplicate = true)
        assertEquals(listOf(InboxRoute, ThreadRoute("1"), ThreadRoute("1")), n.state.value.visibleRoutes())
        scope.cancel()
    }

    @Test
    fun aBoundNavigatorSaysWhichScreenAsks() = runTest {
        val scope = owned()
        val n = StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Member) }, scope)
        val list = n.boundTo(n.state.value.top!!.uid)
        list.navigate(ThreadRoute("1"))
        list.navigate(ThreadRoute("2"))
        assertEquals(listOf(InboxRoute, ThreadRoute("1")), n.state.value.visibleRoutes(), "the list is no longer in front")
        // A command dispatched as it is, and the app's navigator, push regardless.
        list.dispatch(NavCommand.Push(ItemRoute("late")))
        n.navigate(ThreadRoute("2"))
        assertEquals(listOf(InboxRoute, ThreadRoute("1"), ItemRoute("late"), ThreadRoute("2")), n.state.value.visibleRoutes())
        n.twoPane = true
        assertTrue(list.twoPane, "one layout, one state")
        scope.cancel()
    }

    @Test
    fun aDroppedPushKeepsTheLastRefusalAndIsLogged() = runTest {
        val scope = owned()
        val lines = mutableListOf<String>()
        val logger = object : StapelLogger {
            override fun isEnabled(level: LogLevel, tag: String) = true
            override fun log(level: LogLevel, tag: String, message: String, error: Throwable?, fields: Map<String, String>) {
                lines += "$tag: $message"
            }
        }
        val n = StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Member) }, scope, logger = logger)
        n.navigate(HelpRoute)
        val refusal = GuardDecision.Deny(REASON_UNKNOWN_DESTINATION)
        assertEquals(refusal, n.lastRefusal.value)
        assertTrue(lines.isEmpty())
        val reduction = n.dispatch(NavCommand.Push(ThreadRoute("secret"), from = "gone"))
        assertEquals(NavDrop.OriginNotInFront, reduction.dropped)
        assertEquals(refusal, n.lastRefusal.value, "a drop erased the refusal")
        assertEquals(listOf("stapel.navigation: stapel.navigation dropped ThreadRoute: OriginNotInFront (from gone)"), lines)
        scope.cancel()
    }

    private fun TestScope.member(scope: CoroutineScope) =
        StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Member) }, scope)

    @Test
    fun aScreenNoLongerInFrontPopsNothingAndDeliversNothing() = runTest {
        val scope = owned()
        val n = member(scope)
        n.navigate(ThreadRoute("1"))
        n.navigate(ThreadRoute("2"))
        val top = n.boundTo(n.state.value.top!!.uid)
        assertTrue(top.back())
        assertFalse(top.back(), "the second back of one screen")
        assertFalse(top.backTo(testNav.destinationOf(InboxRoute)!!.id))
        val picked = ResultKey("picked", String.serializer())
        top.backWithResult(picked, "late")
        assertEquals(listOf(InboxRoute, ThreadRoute("1")), n.state.value.visibleRoutes())
        var got: String? = null
        val collector = scope.launch { got = n.results(picked).first() }
        advanceUntilIdle()
        assertNull(got, "a dropped result arrived")
        collector.cancel()
        // The app's navigator, and the screen asking as no screen, pop as ever.
        assertTrue(top.unbound.back())
        assertEquals(listOf<Route>(InboxRoute), n.state.value.visibleRoutes())
        scope.cancel()
    }

    @Test
    fun aScreenSaysWhetherItsPushWasTakenAndCanAskAsNoScreen() = runTest {
        val scope = owned()
        val n = member(scope)
        val list: Navigator = n.boundTo(n.state.value.top!!.uid)
        assertTrue(list.tryNavigate(ThreadRoute("1")))
        assertFalse(list.tryNavigate(ThreadRoute("2")), "dropped")
        assertFalse(n.tryNavigate(HelpRoute), "refused")
        assertTrue(list.unbound.tryNavigate(ThreadRoute("2")))
        list.unbound.navigate(ItemRoute("late"))
        assertEquals(listOf(InboxRoute, ThreadRoute("1"), ThreadRoute("2"), ItemRoute("late")), n.state.value.visibleRoutes())
        scope.cancel()
    }

    @Test
    fun openUsesDeepLinksAndRefusesForeignLinks() = runTest {
        val scope = owned()
        val n = StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Member) }, scope, links)
        assertTrue(n.open("https://demo.example/app/settings/security"))
        assertEquals(listOf(SettingsRoute, SecurityRoute), n.state.value.visibleRoutes())
        assertFalse(n.open("https://elsewhere.example/app/chat"))
        assertEquals(testNav.destinationOf(SecurityRoute)?.id, n.linkTarget("https://demo.example/app/settings/security?token=x"))
        assertEquals(null, n.linkTarget("https://elsewhere.example/app/settings/security"))
        scope.cancel()
    }

    @Test
    fun aLinkWhoseScreenIsOnTopChangesNothingAndAStaleOneOpensAgain() = runTest {
        val scope = owned()
        val n = StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Member) }, scope, links)
        assertTrue(n.open("https://demo.example/app/settings/security"))
        val opened = n.state.value
        assertTrue(n.open("https://demo.example/app/settings/security"))
        assertEquals(opened, n.state.value, "the screen on top was rebuilt or stacked again")
        // The person moved on; the same link (an address that no longer follows the screen) opens it again.
        n.navigate(ThreadRoute("1"))
        assertTrue(n.open("https://demo.example/app/settings/security"))
        assertEquals(listOf(SettingsRoute, SecurityRoute), n.state.value.visibleRoutes())
        scope.cancel()
    }

    @Test
    fun aResultReachesTheDestinationBelowExactlyOnce() = runTest {
        val scope = owned()
        val key = ResultKey("picked", String.serializer())
        val n = StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Member) }, scope)
        n.navigate(ThreadRoute("1"))
        n.navigate(ItemRoute("picker"))
        n.backWithResult(key, "blue") // delivered before anybody collects: buffered, not lost
        assertEquals(listOf(InboxRoute, ThreadRoute("1")), n.state.value.visibleRoutes())
        assertEquals("blue", n.results(key).first())
        val later = mutableListOf<String>()
        val job = launch { n.results(key).collect { later += it } }
        advanceUntilIdle()
        assertTrue(later.isEmpty(), "never replayed")
        job.cancel()
        scope.cancel()
    }

    @Test
    fun aRestoredStateIsReconciledWithTheLiveAuthState() = runTest {
        val scope = owned()
        val saved = reduceAll(initialNavState(testNav, redirectPolicy, NavAuthState.Member), redirectPolicy, NavCommand.Push(ThreadRoute("3"))).state
        val restored = NavStateCodec(listOf(authManifest, appManifest)).let { it.decode(it.encode(saved)) }
        val n = StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Anonymous) }, scope, initial = restored)
        assertIs<LoginRoute>(n.state.value.top?.route, "the session ended while the process was dead")
        scope.cancel()
    }

    @Test
    fun externalUrisAreBufferedUntilCollected() = runTest {
        ExternalUris.offer("demoapp://feed")
        ExternalUris.offer("demoapp://app/chat")
        val got = mutableListOf<String>()
        val job = launch { ExternalUris.incoming.collect { got += it } }
        advanceUntilIdle()
        assertEquals(listOf("demoapp://feed", "demoapp://app/chat"), got)
        job.cancel()
    }
}
