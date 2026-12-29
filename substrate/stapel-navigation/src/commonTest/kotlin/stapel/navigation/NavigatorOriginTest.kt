@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.runtime.LogLevel
import stapel.runtime.StapelLogger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A screen that is no longer in front changes no stack, whatever it asks for. */
class NavigatorOriginTest {
    private val links = DeepLinkResolver(testNav, DeepLinkConfig(setOf("demoapp"), setOf("demo.example")))
    private val lines = mutableListOf<String>()
    private val logger = object : StapelLogger {
        override fun isEnabled(level: LogLevel, tag: String) = true
        override fun log(level: LogLevel, tag: String, message: String, error: Throwable?, fields: Map<String, String>) {
            lines += message
        }
    }

    private fun TestScope.member(scope: CoroutineScope) =
        StapelNavigator(testNav, redirectPolicy, { MutableStateFlow(NavAuthState.Member) }, scope, links, logger = logger)

    private fun StapelNavigator.screen() = boundTo(state.value.top!!.uid)

    private val commands: Map<String, (Navigator) -> Unit> = mapOf(
        "Replace" to { n -> n.replace(ItemRoute("late")) },
        "ReplaceAll" to { n -> n.replaceAll(ItemRoute("late")) },
        "SelectTab" to { n -> n.selectTab(DestinationId("feed.home")) },
    )

    private val departures: Map<String, (StapelNavigator) -> Unit> = mapOf(
        "went back" to { n -> n.back() },
        "another screen on top" to { n -> n.navigate(ThreadRoute("next")) },
        "under a dialog" to { n -> n.navigate(ConfirmRoute) },
    )

    @Test
    fun aScreenNoLongerInFrontChangesNothing() = runTest {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val failed = mutableListOf<String>()
        for ((name, command) in commands) {
            for ((departure, leave) in departures) {
                val n = member(scope)
                n.navigate(ThreadRoute("a"))
                val a = n.screen()
                leave(n)
                n.navigate(HelpRoute) // a refusal the drop must not erase
                val refusal = n.lastRefusal.value
                val before = n.state.value
                lines.clear()
                command(a)
                if (n.state.value != before) failed += "$name, $departure: ${n.state.value.visibleRoutes()}"
                if (n.lastRefusal.value != refusal) failed += "$name, $departure: the refusal changed"
                val line = "stapel.navigation dropped $name: OriginNotInFront (from e"
                if (lines.none { it.startsWith(line) }) failed += "$name, $departure: not logged $lines"
                // Asked as no screen, the same command lands.
                command(a.unbound)
                if (n.state.value == before) failed += "$name, $departure: unbound did nothing"
            }
        }
        scope.cancel()
        assertEquals(emptyList(), failed)
    }

    private val link = "https://demo.example/app/settings/security"
    private val linked = listOf<Route>(SettingsRoute, SecurityRoute)

    @Test
    fun aTappedPushsLinkLandsWhoeverOpensItAndWhateverCoversTheScreen() = runTest {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val failed = mutableListOf<String>()
        for ((departure, leave) in departures) {
            for (byScreen in listOf(false, true)) {
                val n = member(scope)
                n.navigate(ThreadRoute("a"))
                val a = n.screen()
                leave(n)
                val opened = (if (byScreen) a else n).open(link)
                if (!opened || n.state.value.visibleRoutes() != linked) failed += "$departure, by the screen: $byScreen: ${n.state.value.visibleRoutes()}"
            }
        }
        scope.cancel()
        assertEquals(emptyList(), failed)
    }

    @Test
    fun aLinkThatStartsTheAppAndASheetOfferedAtTheSameTimeBothOpen() = runTest {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val failed = mutableListOf<String>()
        val offered = linked + ConfirmRoute
        for (resolved in listOf(listOf(NavAuthState.Member), listOf(NavAuthState.Anonymous, NavAuthState.Member))) {
            for (sheetFirst in listOf(false, true)) {
                val auth = MutableStateFlow(NavAuthState.Unresolved)
                val n = StapelNavigator(testNav, redirectPolicy, { auth }, scope, links, logger = logger)
                if (sheetFirst) n.navigate(ConfirmRoute)
                assertTrue(n.open(link))
                assertEquals(emptyList(), n.state.value.visibleRoutes(), "no screen is in front yet")
                if (!sheetFirst) n.navigate(ConfirmRoute)
                resolved.forEach { auth.value = it; testScheduler.advanceUntilIdle() }
                val expected = if (sheetFirst) linked else offered
                if (n.state.value.visibleRoutes() != expected) failed += "$resolved, sheet first: $sheetFirst: ${n.state.value.visibleRoutes()}"
            }
        }
        scope.cancel()
        assertEquals(emptyList(), failed)
    }

    @Test
    fun aScreenInFrontIsObeyed() = runTest {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val failed = mutableListOf<String>()
        for ((name, command) in commands) {
            val n = member(scope)
            n.navigate(ThreadRoute("a"))
            val before = n.state.value
            command(n.screen())
            if (n.state.value == before) failed += name
        }
        scope.cancel()
        assertEquals(emptyList(), failed)
    }

    @Test
    fun inTwoPanesTheTopOfEitherPaneReplaces() = runTest {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val n = member(scope)
        n.twoPane = true
        val list = n.screen()
        fun detail() = n.state.value.panes(testNav, true).detail.map { it.route }

        list.navigate(ThreadRoute("1"))
        list.replace(ThreadRoute("2"), twoPane = true)
        assertEquals(listOf<Route>(ThreadRoute("2")), detail(), "from the list, a detail open beside it")

        val first = n.screen()
        first.navigate(ItemRoute("deeper"))
        val before = n.state.value
        first.replace(ItemRoute("late"), twoPane = true)
        assertEquals(before, n.state.value, "from a detail screen with another above it")

        n.screen().replace(ThreadRoute("3"), twoPane = true)
        assertEquals(listOf<Route>(ThreadRoute("3")), detail(), "from the detail's top: the detail's stack is replaced")

        n.screen().navigate(ItemRoute("deeper"))
        list.replace(ThreadRoute("4"))
        assertEquals(listOf<Route>(ThreadRoute("4")), detail(), "from the list without saying twoPane: the detail, never its top screen alone")

        n.navigate(ConfirmRoute)
        val covered = n.state.value
        list.replace(ThreadRoute("late"), twoPane = true)
        list.replaceAll(ItemRoute("late"))
        assertEquals(covered, n.state.value, "under a dialog neither pane is in front")
        assertNull(n.lastRefusal.value)
        scope.cancel()
    }

    @Test
    fun aLayoutReadBeforeTheWindowNarrowedDoesNotPutTheListInFront() = runTest {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val n = member(scope)
        val list = n.screen()
        n.navigate(ThreadRoute("1"))
        val narrowed = n.state.value
        list.replace(ThreadRoute("late"), twoPane = true)
        assertEquals(narrowed, n.state.value)
        scope.cancel()
    }

    // MODULE.md quotes this line.
    private fun Navigator.backOrClose(closeApp: () -> Unit) {
        if (!back() && isInFront) closeApp()
    }

    @Test
    fun aFalseBackSaysWhetherThereWasNothingToPop() = runTest {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val n = member(scope)
        val root = n.screen()
        n.navigate(ThreadRoute("a"))
        val a = n.screen()
        var closed = 0
        a.backOrClose { closed++ }
        a.backOrClose { closed++ } // the second tap: the screen has left
        assertEquals(0, closed)
        root.backOrClose { closed++ }
        assertEquals(1, closed, "the root in front has nothing to pop")
        scope.cancel()
    }

    @Test
    fun aScreenSaysWhetherItIsInFront() = runTest {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val n = member(scope)
        val list = n.screen()
        n.navigate(ThreadRoute("a"))
        val a = n.screen()
        val seen = mutableListOf(n.isInFront, list.isInFront, a.isInFront, list.unbound.isInFront)
        n.twoPane = true
        seen += list.isInFront // beside the detail
        n.navigate(ConfirmRoute)
        seen += listOf(list.isInFront, a.isInFront) // under a dialog
        scope.cancel()
        assertEquals(listOf(true, false, true, true, true, false, false), seen)
    }
}
