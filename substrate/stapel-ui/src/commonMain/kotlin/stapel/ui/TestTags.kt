package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/**
 * Whether the subtree emits test tags. Off by default: every tag `stapel-ui` writes (the theme's derived
 * tags, `optionalTestTag`, `stapel.ui.interaction`) returns its receiver unchanged, so no semantics node
 * carries a tag. `stapel-app` provides it from `StapelEnvironment.testTags` (on under the prototype
 * posture, off under live); tests turn it on with `stapel-ui-testing`'s `StapelTestContent`. A forgotten
 * switch fails a test loudly (its tag is not found) instead of leaking tags into a release build.
 */
public val LocalStapelTestTags: ProvidableCompositionLocal<Boolean> = staticCompositionLocalOf { false }

/**
 * The one place `stapel-ui` writes a test tag: [id] as the tag while [LocalStapelTestTags] is on, else the
 * receiver itself (no element, no semantics node).
 */
@Composable
@ReadOnlyComposable
internal fun Modifier.stapelTag(id: String?): Modifier {
    // Read unconditionally: a read behind a condition costs a replace group (slot-table space) per call.
    val on = LocalStapelTestTags.current
    return if (on && id != null) testTag(id) else this
}
