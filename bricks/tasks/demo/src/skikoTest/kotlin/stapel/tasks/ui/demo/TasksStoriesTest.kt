package stapel.tasks.ui.demo

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.showcase.StoryCanvas
import stapel.showcase.StoryTarget
import stapel.tasks.ui.TasksTestTags
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.material3.StapelMaterialTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TasksStoriesTest {
    @Test
    fun theStoriesCoverTheScreenTable() {
        assertEquals("tasks", storyCatalog.id)
        val covered = storyCatalog.stories.flatMap { it.covers }.filterIsInstance<StoryTarget.Screen>().map { it.name }.toSet()
        assertEquals(setOf("Boards", "Board", "Task"), covered)
        assertTrue(storyCatalog.environment.locales.containsAll(listOf("en", "ru")))
    }

    @Test
    fun everyStoryRendersWithBothSkinsInBothLocalesWithNoUnresolvedKey() = runComposeUiTest {
        val stories = storyCatalog.stories
        var index by mutableStateOf(0)
        var material by mutableStateOf(false)
        var locale by mutableStateOf("en")
        setContent {
            val strings = remember(locale) {
                StapelStrings { initialLocale = locale; register(CoreUiBundle); storyCatalog.environment.bundles.forEach { register(it) } }
            }
            val layout = stapelLayout(StapelDefaultTokens, 390.dp, input = StapelInput.Touch, platformTouchFloor = 44.dp)
            val body = @androidx.compose.runtime.Composable {
                storyCatalog.environment.provide { Box(Modifier.testTag("story")) { StoryCanvas(stories[index]) } }
            }
            if (material) StapelMaterialTheme(mode = ThemeMode.Dark, strings = strings, layout = layout, content = body)
            else StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
        }
        for (m in listOf(false, true)) for (l in listOf("en", "ru")) for (i in stories.indices) {
            material = m
            locale = l
            index = i
            waitForIdle()
            onNodeWithTag("story").assertExists("story ${stories[i].id} (material=$m, $l)")
            for (prefix in listOf("tasks.", "stapel.ui.")) {
                assertTrue(onAllNodes(hasText(prefix, substring = true)).fetchSemanticsNodes().isEmpty(), "unresolved $prefix key in ${stories[i].id} ($l)")
            }
        }
    }

    @Test
    fun theBoardOverTheDemoServerMovesACard() = runComposeUiTest {
        setContent {
            val strings = remember { StapelStrings { register(CoreUiBundle); storyCatalog.environment.bundles.forEach { register(it) } } }
            val layout = stapelLayout(StapelDefaultTokens, 390.dp, input = StapelInput.Touch, platformTouchFloor = 44.dp)
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout) {
                storyCatalog.environment.provide { StoryCanvas(storyCatalog.stories.first { it.id == "live" }) }
            }
        }
        awaitUntil { onAllNodes(hasText("Pick a colour for the cover")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(TasksTestTags.card("t1")).performClick()
        awaitUntil { onAllNodes(hasTestTag(TasksTestTags.TASK_COLUMN)).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(TasksTestTags.TASK_COLUMN).performScrollTo().performClick()
        onNodeWithText("Done").performClick()
        waitForIdle()
        onNodeWithTag(TasksTestTags.TASK_CLOSE).performClick()
        awaitUntil { onAllNodes(hasText("Moved to Done.")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(onAllNodes(hasTestTag(TasksTestTags.card("t1"))).fetchSemanticsNodes().isEmpty())
    }
}
