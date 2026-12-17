package stapel.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsPropertiesAndroid
import androidx.compose.ui.semantics.getOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** A dialog, popup or sheet is a window of its own on Android: its content root carries the resource-id flag while tags are on. */
@OptIn(ExperimentalComposeUiApi::class)
class WindowRootTest {
    @Suppress("DEPRECATION") // SemanticsModifier is how a semantics element exposes its configuration off-screen
    private fun Modifier.resourceIdFlag(): Boolean? =
        foldIn<Boolean?>(null) { acc, e -> acc ?: (e as? SemanticsModifier)?.semanticsConfiguration?.getOrNull(SemanticsPropertiesAndroid.TestTagsAsResourceId) }

    @Test
    fun withTagsOnTheWindowRootExposesTagsAsResourceIds() {
        assertEquals(true, Modifier.testTagsWindowRoot(true).resourceIdFlag())
    }

    @Test
    fun withTagsOffTheWindowRootIsTheReceiver() {
        val base = Modifier
        assertSame(base, base.testTagsWindowRoot(false))
        assertEquals(null, base.testTagsWindowRoot(false).resourceIdFlag())
    }
}
