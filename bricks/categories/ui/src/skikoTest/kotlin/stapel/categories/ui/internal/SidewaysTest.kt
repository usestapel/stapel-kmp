package stapel.categories.ui.internal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A row with more behind an edge says so there and nowhere else. */
@OptIn(ExperimentalTestApi::class)
class SidewaysTest {
    /** How dark the row is at its left end, in its middle and at its right end: 1 is untouched. */
    private fun ComposeUiTest.ends(): List<Float> {
        waitForIdle()
        val pixels = onNodeWithTag("row").captureToImage().toPixelMap()
        return listOf(0, pixels.width / 2, pixels.width - 1).map { 1 - pixels[it, pixels.height / 2].red }
    }

    @Test
    fun onlyAnEdgeWithMoreBehindItFades() = runComposeUiTest {
        var tail by mutableStateOf(200.dp)
        setContent {
            Box(Modifier.size(200.dp, 20.dp).background(Color.White).testTag("row")) {
                Row(Modifier.fillMaxWidth().scrollsSideways()) {
                    Box(Modifier.size(200.dp, 20.dp).background(Color.Black).testTag("head"))
                    Box(Modifier.size(tail, 20.dp).background(Color.Black).testTag("tail"))
                }
            }
        }
        val start = ends()
        assertEquals(listOf(1f, 1f), start.take(2))
        assertTrue(start[2] < 0.2f, "more to the right: $start")
        onNodeWithTag("tail").performScrollTo()
        val end = ends()
        assertTrue(end[0] < 0.2f, "more to the left: $end")
        assertEquals(listOf(1f, 1f), end.drop(1))
        tail = 0.dp
        assertEquals(listOf(1f, 1f, 1f), ends(), "a row that fits is left alone")
    }
}
