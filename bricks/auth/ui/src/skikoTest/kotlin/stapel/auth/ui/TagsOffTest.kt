package stapel.auth.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.runtime.CanonViolations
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
        h.content = { SessionsScreen(SessionsState(readySessions(), kotlin.time.Instant.parse("2026-11-19T12:00:00Z")), {}) }
        setContent { h.Render() }
        waitForIdle()
        assertEquals(emptyList(), tagsOf(onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes()))
    }

    /**
     * With tags off a session row's id is not hashed at all: under a strict canon an id `stableKey` refuses
     * (all digits) would throw if it were.
     */
    @Test
    fun withTagsOffNoSessionIdIsHashed() = runComposeUiTest {
        val rows = sessionRows().mapIndexed { i, row -> row.copy(id = "100000$i") }
        CanonViolations.strict = true
        try {
            val h = Harness()
            h.content = { SessionsScreen(SessionsState(readySessions(rows), kotlin.time.Instant.parse("2026-11-19T12:00:00Z")), {}) }
            setContent { h.Render() }
            waitForIdle()
            assertEquals(emptyList(), tagsOf(onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes()))
        } finally {
            CanonViolations.strict = false
            CanonViolations.clear()
        }
    }

    @Test
    fun withTheTestKitTheSameScreenIsTagged() = runComposeUiTest {
        harness { SessionsScreen(SessionsState(readySessions(), kotlin.time.Instant.parse("2026-11-19T12:00:00Z")), {}) }
        waitForIdle()
        assertTrue(tagsOf(onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes()).size > 3)
    }
}
