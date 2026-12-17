package stapel.profiles.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.profiles.presentation.ProfileSettingsState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The release proof for this brick: without the test kit (test tags off, the default and what a build
 * without an explicit `"testTags": true` gets) the screen carries no test tag at all; with the kit the same
 * screen is tagged (so the first test can see tags when there are any).
 */
@OptIn(ExperimentalTestApi::class)
class TagsOffTest {
    private val tagged = SemanticsMatcher.keyIsDefined(SemanticsProperties.TestTag)

    private fun tagsOf(nodes: List<androidx.compose.ui.semantics.SemanticsNode>) =
        nodes.map { it.config[SemanticsProperties.TestTag] }.filter { it != "test.root" }

    @Test
    fun withTagsOffTheScreenCarriesNoTag() = runComposeUiTest {
        val h = Harness()
        h.content = { ProfileSettingsScreen(ProfileSettingsState(profile = ada, loading = false, canUploadAvatar = true), sections, {}, {}, onPickAvatar = {}) }
        setContent { h.Render() }
        waitForIdle()
        assertEquals(emptyList(), tagsOf(onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes()))
    }

    @Test
    fun withTheTestKitTheSameScreenIsTagged() = runComposeUiTest {
        harness { ProfileSettingsScreen(ProfileSettingsState(profile = ada, loading = false, canUploadAvatar = true), sections, {}, {}, onPickAvatar = {}) }
        waitForIdle()
        assertTrue(tagsOf(onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes()).size > 3)
    }
}
