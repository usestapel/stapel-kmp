package stapel.ui.skin

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.ui.StapelTheme

/**
 * How a skin's chrome sits on the content. A host of chrome (the app shell, `StapelPage`) asks the skin
 * through [SkinChromeKey]; a skin that draws docked, opaque bars needs nothing and gets [DockedChrome].
 */
public interface SkinChrome {
    /**
     * True: the navigation bar floats above the content instead of taking a row under it. The host then
     * lays the bar over the content and publishes the room it covers as [LocalStapelBottomChromeInset].
     * The app shell keeps such a bar at every width (in two panes over the list pane) unless the app asks
     * for a side panel.
     */
    public val floatingNavigation: Boolean

    /**
     * True: top bars float above the content instead of taking a row over it. The host lays the bar over
     * the content (inside the same [Host]), so the content scrolls under it, and publishes the room it
     * covers as [LocalStapelTopChromeInset]. False (the default): bars are docked rows.
     */
    public val floatingTopBar: Boolean get() = false

    /**
     * Wraps a content area together with the chrome drawn over it. The host applies the modifier it is
     * given to the content area — and to nothing else — so a skin can capture what its chrome floats over.
     */
    @Composable
    public fun Host(content: @Composable (contentArea: Modifier) -> Unit)

    /**
     * A floating chrome surface of [shape] around [content] (a composer pill, a strip, a round button laid
     * over content). Drawn inside a [Host]'s chrome it may sample the content under it; the default is a
     * raised fill with a hairline.
     */
    @Composable
    public fun Surface(shape: Shape, modifier: Modifier, content: @Composable () -> Unit) {
        val colors = StapelTheme.colors
        Box(modifier.clip(shape).background(colors.surfaceRaised).border(1.dp, colors.borderSubtle, shape)) { content() }
    }

    /**
     * The floating title's surface (the shell's pill around a screen's title). A skin that draws its title
     * without a pill overrides this alone; every other floating surface (a composer pill, a strip, a round
     * button) stays [Surface]. The default is [Surface].
     */
    @Composable
    public fun TitleSurface(shape: Shape, modifier: Modifier, content: @Composable () -> Unit) {
        Surface(shape, modifier, content)
    }

    /**
     * The fade a host draws over the content, under a floating top bar, so the system status bar stays
     * legible over content scrolling under it: the page colour (`surface`, so it follows the theme) behind
     * the status bar, [statusBar] tall, fading out over [StatusBarFade] below it. Nothing when [statusBar]
     * is zero (no status bar: desktop, a window inset elsewhere). Docked chrome draws its bar over the
     * status bar's row and never calls it.
     */
    @Composable
    public fun StatusBarScrim(statusBar: Dp, modifier: Modifier) {
        if (statusBar <= 0.dp) return
        val surface = StapelTheme.colors.surface
        val total = statusBar + StatusBarFade
        val solid = statusBar / total
        Box(
            modifier
                .fillMaxWidth()
                .height(total)
                .background(Brush.verticalGradient(0f to surface, solid to surface, 1f to surface.copy(alpha = 0f))),
        )
    }
}

/** How far below the status bar a floating chrome's [SkinChrome.StatusBarScrim] fades out. */
public val StatusBarFade: Dp = 16.dp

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

/**
 * The room floating top chrome covers at the top of the content area (zero under docked chrome): a
 * floating top bar laid over the content ([SkinChrome.floatingTopBar]). `StapelPage` keeps it clear
 * inside its own scroll; content that scrolls itself adds it to its top content padding.
 */
public val LocalStapelTopChromeInset: ProvidableCompositionLocal<Dp> = compositionLocalOf { 0.dp }
