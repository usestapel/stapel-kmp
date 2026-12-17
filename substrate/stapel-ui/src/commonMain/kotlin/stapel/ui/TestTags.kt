package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import stapel.runtime.instanceKey

/**
 * Whether the subtree emits test tags. Off by default: every tag `stapel-ui` writes (the theme's derived
 * tags, `optionalTestTag`, [stapelTestTag], `stapel.ui.interaction`) returns its receiver unchanged, so no
 * semantics node carries a tag. `stapel-app` provides it from `StapelEnvironment.testTags` (off unless the
 * environment sets it); tests turn it on with `stapel-ui-testing`'s `StapelTestContent`. A forgotten switch
 * fails a test loudly (its tag is not found) instead of leaking tags into a release build.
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

/**
 * Tags an element that is not an interaction (a screen root, a list, a status line) with [tag] while test
 * tags are on ([LocalStapelTestTags]); returns the receiver while they are off. The only way library and
 * app code writes a tag by hand: a raw `Modifier.testTag` in a main source set fails the build's
 * `checkSourceRules` (G-U1). An interaction is tagged by its event instead (`stapel.ui.interaction`).
 */
@Composable
@ReadOnlyComposable
public fun Modifier.stapelTestTag(tag: String): Modifier = stapelTag(tag)

/**
 * Tags one instance of a repeated element: `<tag>#<key>` while test tags are on (see [stapelTagOf]),
 * computed only then; the receiver while they are off.
 *
 * @param key a stable business key, 1–64 characters of `[A-Za-z0-9_-]`; never a person's data (pass
 *   `stapel.runtime.stableKey(raw)` for an opaque, high-entropy personal id such as a session id; never
 *   hash a phone number, an e-mail or a sequential id into a tag). A malformed key is reported
 *   (`stapel.canon`, a test kit throws) and replaced by its stable key.
 */
@Composable
@ReadOnlyComposable
public fun Modifier.stapelTestTag(tag: String, key: String): Modifier {
    val on = LocalStapelTestTags.current
    return if (on) testTag(stapelTagOf(tag, key)) else this
}

/**
 * The tag [stapelTestTag] writes for instance [key] of [tag]: `<tag>#<key>`, the shape of a keyed
 * interaction identity. Tests and `*TestTags` helpers compute tags with it.
 */
public fun stapelTagOf(tag: String, key: String): String = "$tag#${instanceKey(tag, key)}"

/**
 * Puts the test tags of a window's content where platform UI tests find them: on Android, while test tags
 * are on, the content of this element exposes each tag as its view resource id (`testTagsAsResourceId`) for
 * UI Automator and Appium; elsewhere, and with tags off, the receiver itself. Android dialogs, popups and
 * sheets are windows of their own that the app root's flag does not reach, so every window host of the
 * library and its skins (a dialog, a popup menu, a sheet) applies this to its content's root.
 */
@Composable
@ReadOnlyComposable
public fun Modifier.testTagsWindowRoot(): Modifier = testTagsWindowRoot(LocalStapelTestTags.current)

/** [testTagsWindowRoot] for an explicit [on]: the platform's window-root flag, or the receiver. */
public fun Modifier.testTagsWindowRoot(on: Boolean): Modifier = if (on) platformTagsWindowRoot() else this

/** Android: `semantics { testTagsAsResourceId = true }`; elsewhere the receiver. */
internal expect fun Modifier.platformTagsWindowRoot(): Modifier
