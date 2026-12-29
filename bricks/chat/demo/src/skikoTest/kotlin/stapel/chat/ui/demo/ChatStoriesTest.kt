package stapel.chat.ui.demo

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.showcase.StoryCanvas
import stapel.showcase.StoryTarget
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
import kotlin.time.Duration.Companion.minutes

/** A bound on a hang, not on speed: the test draws every story in each skin and locale. */
private val RENDER_TIMEOUT = 10.minutes

@OptIn(ExperimentalTestApi::class)
class ChatStoriesTest {
    @Test
    fun theCatalogueCoversTheScreenTable() {
        assertEquals("chat", storyCatalog.id)
        val covered = storyCatalog.stories.flatMap { it.covers }.filterIsInstance<StoryTarget.Screen>().map { it.name }.toSet()
        assertEquals(setOf("ConversationList", "Thread", "PeoplePicker", "DirectOpen"), covered)
        assertTrue(storyCatalog.environment.locales.containsAll(listOf("en", "ru")))
    }

    @Test
    fun thePictureStoriesShowThePreviewAndTheEditorOnTheirFirstFrame() = runComposeUiTest {
        // Effect-free first frames: the pictures are handed over decoded, nothing waits on a load.
        var current by mutableStateOf<stapel.showcase.Story?>(null)
        setContent {
            val strings = remember { StapelStrings { initialLocale = "en"; register(CoreUiBundle); storyCatalog.environment.bundles.forEach { register(it) } } }
            val layout = stapelLayout(StapelDefaultTokens, 390.dp, input = StapelInput.Touch, platformTouchFloor = 44.dp)
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout) {
                current?.let { story -> storyCatalog.environment.provide { StoryCanvas(story) } }
            }
        }
        mainClock.autoAdvance = false
        val shows = listOf(
            "thread.picture_confirm" to stapel.image.editor.ImageConfirmTags.PRIMARY,
            "thread.picture_reedit" to stapel.image.editor.ImageEditorTags.DONE,
        )
        for ((id, tag) in shows) {
            current = null
            mainClock.advanceTimeByFrame()
            current = storyCatalog.stories.single { it.id == id }
            mainClock.advanceTimeByFrame()
            assertTrue(
                onAllNodes(androidx.compose.ui.test.hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
                "$id shows $tag on its first frame",
            )
        }
    }

    @Test
    fun everyStoryRendersWithBothSkinsInBothLocalesWithNoUnresolvedKey() = runComposeUiTest(testTimeout = RENDER_TIMEOUT) {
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
            for (prefix in listOf("chat.", "stapel.image_editor.", "stapel.ui.")) {
                assertTrue(onAllNodes(hasText(prefix, substring = true)).fetchSemanticsNodes().isEmpty(), "unresolved $prefix key in ${stories[i].id} ($l)")
            }
        }
    }
}
