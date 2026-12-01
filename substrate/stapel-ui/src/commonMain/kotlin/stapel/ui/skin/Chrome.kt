package stapel.ui.skin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How a skin's chrome sits on the content. A host of chrome (the app shell) asks the skin through
 * [SkinChromeKey]; a skin that draws docked, opaque bars needs nothing and gets [DockedChrome].
 */
public interface SkinChrome {
    /**
     * True: the navigation bar floats above the content instead of taking a row under it. The host then
     * lays the bar over the content and publishes the room it covers as [LocalStapelBottomChromeInset].
     */
    public val floatingNavigation: Boolean

    /**
     * Wraps a content area together with the chrome drawn over it. The host applies the modifier it is
     * given to the content area — and to nothing else — so a skin can capture what its chrome floats over.
     */
    @Composable
    public fun Host(content: @Composable (contentArea: Modifier) -> Unit)
}

/** Docked, opaque chrome: nothing floats, nothing is captured. */
public object DockedChrome : SkinChrome {
    override val floatingNavigation: Boolean get() = false

    @Composable
    override fun Host(content: @Composable (contentArea: Modifier) -> Unit) {
        content(Modifier)
    }
}

/** The skin's [SkinChrome]; a skin returns its own from `StapelSkin.extension`. */
public val SkinChromeKey: SkinExtensionKey<SkinChrome> = SkinExtensionKey("stapel.chrome", DockedChrome)

/**
 * The room floating bottom chrome covers at the bottom of the content area (zero under docked chrome).
 * `StapelPage` keeps it clear — inside its own scroll, so the content passes under the chrome — and
 * `LoadList` adds it to its content padding; other content that scrolls itself does the same.
 */
public val LocalStapelBottomChromeInset: ProvidableCompositionLocal<Dp> = compositionLocalOf { 0.dp }
