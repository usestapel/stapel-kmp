package stapel.chat.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import stapel.tokens.ThemeMode
import stapel.ui.StapelColors
import stapel.ui.StapelTheme
import stapel.ui.skin.SkinChrome
import stapel.ui.skin.SkinChromeKey
import stapel.ui.skin.SkinExtensionKey

/**
 * The chat's own colours. Bubbles need a mine / other pair that is not a plain role of the §68
 * dictionary, so the brick derives one from the roles ([ChatPalette.from]) and a skin may replace it
 * through [ChatSkin.palette]. No colour here is a literal.
 *
 * @property background behind the thread (the bubbles sit on it).
 * @property mineBubble the viewer's bubble fill.
 * @property mineText text on [mineBubble].
 * @property mineMeta time and ticks on [mineBubble].
 * @property otherBubble everyone else's bubble fill.
 * @property otherText text on [otherBubble].
 * @property otherMeta time on [otherBubble].
 * @property accent quote bars, quoted authors, read ticks, the send disc.
 * @property onAccent the glyph on an [accent] fill.
 * @property chip day chips and system lines.
 * @property onChip text on [chip].
 * @property mediaScrim the badge over a picture (time on a photo); always the dark side of the mode.
 * @property onMediaScrim text on [mediaScrim].
 * @property highlight the flash over a bubble reached through its quote.
 * @property failed the marker of a refused send.
 */
@Immutable
public class ChatPalette(
    public val background: Color,
    public val mineBubble: Color,
    public val mineText: Color,
    public val mineMeta: Color,
    public val otherBubble: Color,
    public val otherText: Color,
    public val otherMeta: Color,
    public val accent: Color,
    public val onAccent: Color,
    public val chip: Color,
    public val onChip: Color,
    public val mediaScrim: Color,
    public val onMediaScrim: Color,
    public val highlight: Color,
    public val failed: Color,
) {
    /** Bubble fill for a side. */
    public fun bubble(mine: Boolean): Color = if (mine) mineBubble else otherBubble

    /** Text colour for a side. */
    public fun text(mine: Boolean): Color = if (mine) mineText else otherText

    /** Meta (time, ticks) colour for a side. */
    public fun meta(mine: Boolean): Color = if (mine) mineMeta else otherMeta

    /** Derivations from the roles. */
    public companion object {
        /**
         * The default palette from [colors]: the thread on `surface-sunken`; the viewer's bubbles in
         * `brand-subtle` with `text`; everyone else's in `surface-raised` with `text`; meta in
         * `text-muted`; quotes, read ticks and the send disc in `brand` (glyph `text-on-accent`); chips in
         * `surface-raised` with `text-muted`; the picture badge on the darker of `text` / `surface`;
         * the quote flash `brand-subtle`; a refused send `error`.
         */
        public fun from(colors: StapelColors, mode: ThemeMode): ChatPalette {
            val dark = mode == ThemeMode.Dark
            return ChatPalette(
                background = colors.surfaceSunken,
                mineBubble = colors.brandSubtle,
                mineText = colors.text,
                mineMeta = colors.textMuted,
                otherBubble = colors.surfaceRaised,
                otherText = colors.text,
                otherMeta = colors.textMuted,
                accent = colors.brand,
                onAccent = colors.textOnAccent,
                chip = colors.surfaceRaised,
                onChip = colors.textMuted,
                mediaScrim = (if (dark) colors.surface else colors.text).copy(alpha = 0.55f),
                onMediaScrim = if (dark) colors.text else colors.surface,
                highlight = colors.brand.copy(alpha = 0.28f),
                failed = colors.error,
            )
        }
    }
}

/**
 * The chat's own widgets, restyled by a skin through `StapelSkin.extension(ChatSkinKey)`. Everything
 * else the screens draw goes through the StapelSkin slots (top bar, list rows, menu, banner, avatar),
 * so a skin that replaces those restyles the chat with no chat-specific code. The defaults are flat;
 * a glass skin answers [Backdrop] by capturing the thread and [Floating] by drawing glass over it.
 */
@Stable
public interface ChatSkin {
    /** The bubble palette (default: [ChatPalette.from] the theme's roles). */
    @Composable
    public fun palette(): ChatPalette

    /**
     * The thread's message area, the content the floating chrome (composer, reply strip, scroll button)
     * lies over. It is already the content of the skin chrome's host (the thread screen captures it there
     * for a glass skin); the default draws it as it is.
     */
    @Composable
    public fun Backdrop(modifier: Modifier, content: @Composable () -> Unit)

    /** A floating chrome surface of [shape] around [content] (the composer pill, a strip, a round button). */
    @Composable
    public fun Floating(shape: Shape, modifier: Modifier, content: @Composable () -> Unit)
}

/**
 * The chat widgets drawn through the skin's chrome ([SkinChromeKey]): role colours; the thread screen
 * hosts its message area in the chrome's [SkinChrome.Host] and floating chrome is its [SkinChrome.Surface]
 * (this [Backdrop] draws the area as it is). Under docked
 * chrome (Material 3, Foundation) that is the message area as it is and a raised fill with a hairline;
 * under a glass skin the thread is captured once and the composer, the strips and the round button are
 * glass over it, while the bubbles stay opaque. The thread has no background picture.
 */
public object DefaultChatSkin : ChatSkin {
    @Composable
    override fun palette(): ChatPalette = ChatPalette.from(StapelTheme.colors, StapelTheme.mode)

    @Composable
    override fun Backdrop(modifier: Modifier, content: @Composable () -> Unit) {
        Box(modifier) { content() }
    }

    @Composable
    override fun Floating(shape: Shape, modifier: Modifier, content: @Composable () -> Unit) {
        StapelTheme.skin.extension(SkinChromeKey).Surface(shape, modifier, content)
    }
}

/** The key under which a skin may supply its own [ChatSkin]. */
public val ChatSkinKey: SkinExtensionKey<ChatSkin> = SkinExtensionKey("stapel.chat", DefaultChatSkin)

/** The current skin's chat widgets. */
@Composable
internal fun chatSkin(): ChatSkin = StapelTheme.skin.extension(ChatSkinKey)
