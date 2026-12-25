package stapel.workspaces.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiBundle
import stapel.i18n.CoreUiStrings
import stapel.i18n.StapelStrings
import stapel.result.TransportFailure
import stapel.result.text.ErrorTextResolver
import stapel.runtime.Analytics
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelErrorText
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.material3.StapelMaterialTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import stapel.workspaces.error.WorkspacesError
import stapel.workspaces.model.ActiveWorkspaceState
import stapel.workspaces.model.Workspace
import stapel.workspaces.model.WorkspaceList
import stapel.workspaces.model.WorkspaceRefusal
import stapel.workspaces.presentation.WorkspacesIntent
import stapel.workspaces.presentation.WorkspacesState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The default screens under both skins and locales: what they draw, emit and record. */
@OptIn(ExperimentalTestApi::class)
class ScreensTest {
    private class Recorder : Analytics {
        val tracked = mutableListOf<String>()
        override fun track(event: String, props: Map<String, String>) {
            tracked += event
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    private val recorder = Recorder()
    private var material by mutableStateOf(false)
    private var locale by mutableStateOf("en")
    private var fontScale by mutableStateOf(1f)
    private val intents = mutableListOf<WorkspacesIntent>()
    private val calls = mutableListOf<String>()

    private val a = Workspace("a", "Garden", role = "owner", memberCount = 3)
    private val b = Workspace("b", "Library", role = "librarian", memberCount = 1)
    private val ready = WorkspacesState(ActiveWorkspaceState.Active(a), WorkspaceList(listOf(a, b)), loading = false)
    private val offline = WorkspacesError.of(TransportFailure.Offline("test"))
    private val actions = WorkspacesActions({ intents += it }, onChoose = { calls += "choose" }, onCreate = { calls += "create" }, onSecondFactor = { calls += "factor" })
    private val plain = WorkspacesActions({ intents += it }, onChoose = { calls += "choose" })

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        key(material, locale, fontScale) {
            val strings = remember { StapelStrings { initialLocale = locale; register(CoreUiBundle); register(WorkspacesUiBundle) } }
            val layout = stapelLayout(StapelDefaultTokens, 360.dp, input = StapelInput.Touch, platformTouchFloor = 48.dp)
            CompositionLocalProvider(
                LocalStapelErrorText provides ErrorTextResolver(workspacesErrorCatalogs()),
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalStapelAnalytics provides recorder,
            ) {
                val body: @Composable () -> Unit = { Box(Modifier.size(360.dp, 720.dp)) { content() } }
                if (material) StapelMaterialTheme(mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
                else StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
            }
        }
    }

    private fun ComposeUiTest.eachVariant(block: (String) -> Unit) {
        for (m in listOf(false, true)) for (l in listOf("en", "ru")) for (scale in listOf(1f, 2f)) {
            material = m
            locale = l
            fontScale = scale
            waitForIdle()
            intents.clear()
            calls.clear()
            recorder.tracked.clear()
            block("material=$m $l x$scale")
        }
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun text(key: stapel.i18n.StringKey) = StapelStrings { initialLocale = locale; register(CoreUiBundle); register(WorkspacesUiBundle) }.t(key)

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    @Test
    fun theSwitcherNamesTheWorkspaceAndOpensTheList() = runComposeUiTest {
        show { WorkspaceChip(ready, plain) }
        eachVariant { v ->
            assertTrue(onAllNodes(hasContentDescription("Garden", substring = true)).fetchSemanticsNodes().isNotEmpty(), v)
            tap(WorkspacesTestTags.SWITCHER)
            assertEquals(listOf("choose"), calls, v)
        }
    }

    @Test
    fun aLongNameIsCutOnTheChipOnly() = runComposeUiTest {
        val long = "Library of the old town and its reading rooms"
        show { WorkspaceChip(ready.copy(active = ActiveWorkspaceState.Active(b.copy(name = long))), plain) }
        assertTrue(onAllNodes(hasContentDescription(long, substring = true)).fetchSemanticsNodes().isNotEmpty(), "the full name is not announced")
        assertTrue(shows("Library of the old tow…"))
        assertEquals("a".repeat(21) + "…", shortened("a".repeat(21) + "\uD83C\uDF3F tail"), "half of a pair was kept")
    }

    @Test
    fun theSwitcherWithoutAWorkspaceSaysWhyOrIsAbsent() = runComposeUiTest {
        var state by mutableStateOf(WorkspacesState())
        var offered by mutableStateOf(plain)
        show { WorkspaceChip(state, offered) }
        eachVariant { v ->
            state = WorkspacesState()
            waitForIdle()
            onNodeWithTag(WorkspacesTestTags.SWITCHER).assertIsNotEnabled()
            state = WorkspacesState(ActiveWorkspaceState.Failed(offline), loading = false, loadError = offline)
            waitForIdle()
            tap(WorkspacesTestTags.SWITCHER)
            assertEquals(listOf<WorkspacesIntent>(WorkspacesIntent.Refresh), intents, v)
            assertEquals(listOf("workspaces.load.retried"), recorder.tracked, v)
            state = WorkspacesState(ActiveWorkspaceState.None(canCreate = false, isGuest = false), WorkspaceList(emptyList()), loading = false)
            waitForIdle()
            assertFalse(exists(WorkspacesTestTags.SWITCHER), "$v: a control with nothing behind it")
            offered = actions
            waitForIdle()
            assertTrue(exists(WorkspacesTestTags.SWITCHER), v)
            offered = plain
            waitForIdle()
        }
    }

    @Test
    fun theListMarksTheActiveOneAndAPickIsSentAndRecorded() = runComposeUiTest {
        show { WorkspacesPageScreen(ready, plain) }
        eachVariant { v ->
            onNodeWithTag(WorkspacesTestTags.item("a")).assertIsSelected()
            assertTrue(shows(text(WorkspacesStrings.role("owner")!!)), v)
            assertTrue(shows("librarian"), "$v: a role of the installation is shown as it is")
            assertFalse(exists(WorkspacesTestTags.CREATE), "$v: creating is off by default")
            tap(WorkspacesTestTags.item("b"))
            assertEquals(listOf<WorkspacesIntent>(WorkspacesIntent.Select("b")), intents, v)
            assertEquals(listOf("workspaces.workspace.selected"), recorder.tracked, v)
        }
    }

    @Test
    fun aRefusedWorkspaceSaysSoAndCanBeTriedAndASwitchLocksTheRest() = runComposeUiTest {
        val list = WorkspaceList(listOf(a, b), unavailable = mapOf("b" to WorkspaceRefusal.NotAdmitted))
        var state by mutableStateOf(ready.copy(list = list))
        show { WorkspacesPageScreen(state, plain) }
        eachVariant { v ->
            assertTrue(shows(text(WorkspacesStrings.NoAccess)), v)
            tap(WorkspacesTestTags.item("b"))
            assertEquals(1, intents.size, v)
        }
        state = ready.copy(switchingTo = "b", error = offline)
        waitForIdle()
        onNodeWithTag(WorkspacesTestTags.item("a")).assertIsNotEnabled()
        assertTrue(exists(WorkspacesTestTags.ERROR))
    }

    @Test
    fun withoutAWorkspaceThePageSaysWhatCanBeDone() = runComposeUiTest {
        var state by mutableStateOf(WorkspacesState(ActiveWorkspaceState.None(canCreate = true, isGuest = false), WorkspaceList(emptyList()), loading = false))
        var offered by mutableStateOf(actions)
        show { WorkspaceBlockedScreen(state, offered) }
        eachVariant { v ->
            offered = actions
            waitForIdle()
            tap(WorkspacesTestTags.CREATE)
            assertEquals(listOf("create"), calls, v)
            offered = plain
            waitForIdle()
            assertFalse(exists(WorkspacesTestTags.CREATE), v)
            assertTrue(shows(text(WorkspacesStrings.NoneClosed)), v)
        }
        state = state.copy(list = WorkspaceList(listOf(a), unavailable = mapOf("a" to WorkspaceRefusal.NotAdmitted)))
        waitForIdle()
        tap(WorkspacesTestTags.CHOOSE_ANOTHER)
        assertEquals("choose", calls.last(), "every workspace refused and there is no way to try again")
    }

    @Test
    fun aRefusedAdmissionIsNotToldAsHavingNoWorkspaceAndCanBeTriedAgain() = runComposeUiTest {
        val refused = WorkspaceList(listOf(a), unavailable = mapOf("a" to WorkspaceRefusal.NotAdmitted))
        val state = WorkspacesState(ActiveWorkspaceState.None(canCreate = false, isGuest = false), refused, loading = false)
        show { WorkspaceBlockedScreen(state, plain) }
        eachVariant { v ->
            assertTrue(shows(text(WorkspacesStrings.NotAdmitted)) && shows(text(WorkspacesStrings.NotAdmittedHint)), v)
            assertFalse(shows(text(WorkspacesStrings.NoneTitle)), v)
            intents.clear()
            tap(WorkspacesTestTags.RETRY)
            assertEquals<List<Any>>(listOf(WorkspacesIntent.Refresh), intents.toList(), v)
        }
    }

    @Test
    fun aSuspendedMembershipSaysSoInTheListAndWhenThereIsNowhereElse() = runComposeUiTest {
        fun suspended(reason: String?) = WorkspaceList(listOf(a, b), unavailable = mapOf("b" to WorkspaceRefusal.Suspended(reason)))
        var state by mutableStateOf(ready.copy(list = suspended("no_mfa")))
        var blocked by mutableStateOf(false)
        show { if (blocked) WorkspaceBlockedScreen(state, plain) else WorkspacesPageScreen(state, plain) }
        eachVariant { v ->
            blocked = false
            state = ready.copy(list = suspended("no_mfa"))
            waitForIdle()
            assertTrue(shows(text(WorkspacesStrings.suspended("no_mfa"))), v)
            state = ready.copy(list = suspended("a reason of tomorrow"))
            waitForIdle()
            assertTrue(shows(text(WorkspacesStrings.Suspended)), v)
            assertFalse(shows(text(WorkspacesStrings.NoAccess)), v)
            state = state.copy(active = ActiveWorkspaceState.None(canCreate = false, isGuest = false))
            blocked = true
            waitForIdle()
            assertTrue(shows(text(WorkspacesStrings.Suspended)) && shows(text(WorkspacesStrings.SuspendedHint)), v)
            assertFalse(shows(text(WorkspacesStrings.NoneTitle)), v)
        }
    }

    @Test
    fun aSecondFactorIsStartedByTheAppOrRetried() = runComposeUiTest {
        var offered by mutableStateOf(actions)
        show { WorkspaceBlockedScreen(ready.copy(active = ActiveWorkspaceState.SecondFactorRequired(a)), offered) }
        eachVariant { v ->
            offered = actions
            waitForIdle()
            tap(WorkspacesTestTags.SECOND_FACTOR)
            tap(WorkspacesTestTags.CHOOSE_ANOTHER)
            assertEquals(listOf("factor", "choose"), calls, v)
            offered = plain
            waitForIdle()
            assertTrue(shows(text(CoreUiStrings.Retry)), v)
            tap(WorkspacesTestTags.SECOND_FACTOR)
            assertEquals(listOf<WorkspacesIntent>(WorkspacesIntent.Refresh), intents, v)
        }
    }

    @Test
    fun anActiveWorkspaceIsNotCovered() = runComposeUiTest {
        show { WorkspaceBlockedScreen(ready, actions) }
        eachVariant { v -> assertFalse(exists(WorkspacesTestTags.BLOCKED), v) }
    }

    @Test
    fun aNewWorkspaceNeedsAName() = runComposeUiTest {
        show { CreateWorkspaceDialog(ready, { intents += it }, {}) }
        eachVariant { v ->
            tap(WorkspacesTestTags.CREATE_SUBMIT)
            assertEquals(emptyList(), intents, "$v: a nameless workspace was sent")
            onNodeWithTag(WorkspacesTestTags.CREATE_NAME).performTextInput("Attic")
            waitForIdle()
            tap(WorkspacesTestTags.CREATE_SUBMIT)
            assertEquals(listOf<WorkspacesIntent>(WorkspacesIntent.Create("Attic")), intents, v)
        }
    }
}
