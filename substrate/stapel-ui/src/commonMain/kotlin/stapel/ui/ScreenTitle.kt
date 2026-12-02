package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import stapel.ui.skin.AvatarSpec

/**
 * What a hosted screen tells the chrome that names it: the title, and optionally the line under it and
 * an avatar before it (the chrome's bar draws them through the skin's top bar).
 *
 * @property text the title.
 * @property subtitle the line under the title (a status, a count); null: none.
 * @property avatar an avatar before the title; null: none.
 */
@Immutable
public class ChromeTitleSpec(
    public val text: String,
    public val subtitle: String? = null,
    public val avatar: AvatarSpec? = null,
)

/**
 * The title of a chrome that names the screen it hosts: an app shell's top bar, or a [StapelPage]
 * drawing its own bar from `title`. A hosted screen publishes its title here with [StapelScreenTitle]
 * instead of drawing a heading, so the title appears once. The chrome shows [spec] when it is set
 * and its own label (the destination's) otherwise.
 *
 * The rule, for every screen of every brick: the chrome owns the title when the screen is hosted in a
 * chrome with a title ([LocalStapelChromeTitle] provided); the screen draws its own heading only when
 * hosted bare.
 */
@Stable
public class StapelChromeTitle {
    private val published = mutableStateListOf<Pair<Any, ChromeTitleSpec>>()

    /** What the most recently composed hosted screen published; null = none. */
    public val spec: ChromeTitleSpec? get() = published.lastOrNull()?.second

    /** The title the most recently composed hosted screen published; null = none. */
    public val current: String? get() = spec?.text

    internal fun publish(owner: Any, title: ChromeTitleSpec) {
        val index = published.indexOfFirst { it.first === owner }
        if (index >= 0) {
            val old = published[index].second
            if (old.text != title.text || old.subtitle != title.subtitle || !sameAvatar(old.avatar, title.avatar)) published[index] = owner to title
        } else {
            published += owner to title
        }
    }

    internal fun withdraw(owner: Any) {
        published.removeAll { it.first === owner }
    }
}

/** The chrome title the current screen is hosted under; null = hosted bare (the screen draws its heading). */
public val LocalStapelChromeTitle: ProvidableCompositionLocal<StapelChromeTitle?> = staticCompositionLocalOf { null }

/**
 * A screen's title: published to the hosting chrome ([LocalStapelChromeTitle]) when there is one —
 * with [subtitle] and [avatar], which the chrome's bar draws — or drawn as the page heading (heading
 * semantics, `type.heading`) when the screen is hosted bare (a bare heading draws the text only: a
 * screen that wants its subtitle and avatar bare draws a `StapelPage(title, subtitle, avatar)`).
 *
 * Dialogs and sheets name themselves through their own `title`; never call this inside one.
 *
 * @param testTag tag of the drawn heading (absent when the chrome shows the title).
 */
@Composable
public fun StapelScreenTitle(
    text: String,
    modifier: Modifier = Modifier,
    testTag: String? = null,
    subtitle: String? = null,
    avatar: AvatarSpec? = null,
) {
    val chrome = LocalStapelChromeTitle.current
    if (chrome == null) {
        StapelText(
            text,
            modifier.semantics { heading() }.then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
            style = StapelTheme.type.heading,
        )
    } else {
        val owner = remember { Any() }
        val spec = ChromeTitleSpec(text, subtitle, avatar)
        // Published on every composition (an avatar spec carries a lambda: no stable key), withdrawn once.
        SideEffect { chrome.publish(owner, spec) }
        DisposableEffect(chrome) { onDispose { chrome.withdraw(owner) } }
    }
}

/** Equal content (a new spec each composition must not republish); callbacks and badges by identity. */
private fun sameAvatar(a: AvatarSpec?, b: AvatarSpec?): Boolean = when {
    a === b -> true
    a == null || b == null -> false
    else -> a.initials == b.initials && a.contentDescription == b.contentDescription && a.size == b.size && a.icon == b.icon &&
        a.image == b.image && a.badge === b.badge && a.badgePlacement == b.badgePlacement && a.onClick === b.onClick && a.testTag == b.testTag
}
