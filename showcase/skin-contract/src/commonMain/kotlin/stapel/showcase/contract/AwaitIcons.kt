package stapel.showcase.contract

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import stapel.tokens.ThemeMode
import stapel.ui.StapelIconIdsDrawn
import stapel.ui.StapelIcons
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Composes every icon of the default set until each has loaded, then clears the content. On jvm and iOS
 * the icons load during composition; in the browser `composeResources` arrive by fetch, so a pixel duty
 * that draws an icon must wait for them once (later compositions read the loaded resources).
 */
@OptIn(ExperimentalTestApi::class)
public suspend fun ComposeUiTest.awaitStapelIcons(timeoutMillis: Long = 10_000): Map<String, ImageVector?> {
    val ids = StapelIconIdsDrawn.toList()
    val resolved = mutableMapOf<String, ImageVector?>()
    setContent {
        StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light) {
            Column { ids.forEach { id -> resolved[id] = StapelIcons.resolve(id) } }
        }
    }
    val deadline = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds
    while (true) {
        awaitIdle()
        // Until it loads, a resource is Compose's 1 x 1 placeholder vector.
        if (ids.all { (resolved[it]?.viewportWidth ?: 0f) > 1f }) break
        if (deadline.hasPassedNow()) break
        withContext(Dispatchers.Default) { delay(10) }
    }
    return resolved.toMap()
}
