package stapel.ui.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.style.TextAlign
import stapel.ui.StapelText
import stapel.ui.skin.TabsSpec
import stapel.ui.skin.TabsVariant
import stapel.ui.skin.ToggleKind
import stapel.ui.skin.ToggleSpec
import stapel.ui.skin.stapelToggle
import stapel.ui.skin.stapelTouchTarget
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import stapel.glass.GlassBackdrop
import stapel.glass.GlassLens
import stapel.glass.GlassStyle
import stapel.glass.GlassSupport
import stapel.glass.glass
import stapel.glass.glassBackdrop
import stapel.glass.glassSupport
import stapel.glass.rememberGlassBackdrop
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelReduceMotion
import stapel.ui.StapelIconView
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.skin.IconButtonSpec
import stapel.ui.skin.NavigationItemSpec
import stapel.ui.skin.NavigationSpec
import stapel.ui.skin.SkinChrome
import stapel.ui.skin.SkinChromeKey
import stapel.ui.skin.SkinExtensionKey
import stapel.ui.skin.StapelSkin
import stapel.ui.StapelTone
import stapel.ui.skin.optionalTestTag
import stapel.ui.stapelFocusRing
import kotlin.math.roundToInt

/** The backdrop the chrome around this content samples, or null outside a [GlassChrome] host. */
public val LocalGlassBackdrop: ProvidableCompositionLocal<GlassBackdrop?> = staticCompositionLocalOf { null }

/** The measures of the glass chrome. */
public object GlassDefaults {
    /** Height of the navigation island. */
    public val BarHeight: Dp = 58.dp

    /** Width of one destination in the island. */
    public val ItemWidth: Dp = 60.dp

    /** Room above and below the island. */
    public val BarMargin: Dp = 10.dp

    /** Diameter of the magnifier (it pokes out of the island). */
    public val MagnifierSize: Dp = 64.dp

    /** How much the magnifier enlarges. */
    public const val MAGNIFICATION: Float = 1.45f

    /** Diameter of a round glass button. */
    public val ButtonSize: Dp = 44.dp

    /** Track of a switch. */
    public val SwitchWidth: Dp = 52.dp

    /** Height of a switch track. */
    public val SwitchHeight: Dp = 32.dp

    /** Least height of a segmented control. */
    public val SegmentedHeight: Dp = 46.dp
}

/** Floating chrome over one captured content area. */
public object GlassChrome : SkinChrome {
    /** Always true: the island floats. */
    override val floatingNavigation: Boolean get() = true

    /** One backdrop for this content area: provided as [LocalGlassBackdrop], captured through the modifier. */
    @Composable
    override fun Host(content: @Composable (contentArea: Modifier) -> Unit) {
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) { content(Modifier.glassBackdrop(backdrop)) }
    }
}

/**
 * The glass skin: chrome is glass, content stays flat. The navigation bar is a floating island as wide
 * as its destinations (a neutral pill slides to the selected one; a long press raises a magnifier that
 * follows the finger and selects on release) and icon buttons are round glass discs; every other slot is
 * [FoundationSkin]'s. Where there is no backdrop to sample (outside a host that uses [GlassChrome], inside
 * the captured content itself, or on a platform without the effect) the same shapes are drawn opaque.
 */
public object GlassSkin : StapelSkin by FoundationSkin {
    /** [GlassChrome] for [SkinChromeKey]; a brick's own default for every other key. */
    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> extension(key: SkinExtensionKey<T>): T = if (key == SkinChromeKey) GlassChrome as T else key.default

    /** A round glass disc with a soft ring behind it. */
    @Composable
    override fun IconButton(spec: IconButtonSpec, modifier: Modifier) {
        val colors = StapelTheme.colors
        val interaction = remember { MutableInteractionSource() }
        val tint = if (spec.tone == StapelTone.Neutral) colors.text else colors.status(spec.tone).base
        Box(
            modifier = modifier
                .size(GlassDefaults.ButtonSize)
                .alpha(if (spec.enabled) 1f else DISABLED_ALPHA)
                .clip(CircleShape)
                .clickable(interactionSource = interaction, indication = null, enabled = spec.enabled, role = Role.Button, onClick = spec.onClick)
                .stapelFocusRing(interaction, CircleShape)
                .semantics { contentDescription = spec.contentDescription }
                .optionalTestTag(spec.testTag),
            contentAlignment = Alignment.Center,
        ) {
            // A soft ring behind the disc: the disc is as wide as the ring but a little shorter, so the ring
            // shows only above and below.
            Box(Modifier.matchParentSize().background(colors.border.copy(alpha = HALO_ALPHA), CircleShape))
            Box(
                Modifier.fillMaxWidth().height(GlassDefaults.ButtonSize * HALO_SQUEEZE).chromeGlass(blur = 24.dp, lens = GlassLens(8.dp, 14.dp), input = true),
                contentAlignment = Alignment.Center,
            ) { StapelIconView(spec.icon, null, tint = tint) }
        }
    }

    /** The floating island: icons only, a sliding selection pill, a magnifier on long press. */
    @Composable
    override fun NavigationBar(spec: NavigationSpec, modifier: Modifier) {
        val colors = StapelTheme.colors
        val dark = StapelTheme.mode == ThemeMode.Dark
        val items = spec.items
        val n = items.size.coerceAtLeast(1)
        val selectedIndex = items.indexOfFirst { it.id == spec.selectedId }
        val itemPx = with(LocalDensity.current) { GlassDefaults.ItemWidth.toPx() }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val still = LocalStapelReduceMotion.current
        val current by rememberUpdatedState(spec)
        val scope = rememberCoroutineScope()
        val backdrop = LocalGlassBackdrop.current
        val magnify = backdrop != null && glassSupport == GlassSupport.Full
        val slide by animateFloatAsState(selectedIndex.coerceAtLeast(0).toFloat(), if (still) tween(0) else spring(stiffness = Spring.StiffnessMediumLow))
        val lens = remember { Animatable(0f) }
        var lensAt by remember { mutableFloatStateOf(0f) }
        val accentIcons = rememberGlassBackdrop()

        // Positions are in destination units along the reading direction; a pointer's x is mirrored in RTL.
        fun indexAt(x: Float): Int = ((if (rtl) n * itemPx - x else x) / itemPx).toInt().coerceIn(0, n - 1)
        fun select(index: Int) {
            val item = current.items.getOrNull(index) ?: return
            current.onSelect(item.id)
        }
        val gestures = Modifier
            .pointerInput(n, itemPx, rtl, magnify, still) {
                detectTapGestures { at ->
                    val index = indexAt(at.x)
                    val from = current.items.indexOfFirst { it.id == current.selectedId }
                    select(index)
                    if (magnify && !still && from >= 0 && from != index) {
                        // The magnifier pops up and rides from the old destination to the new one.
                        scope.launch {
                            lensAt = from.toFloat()
                            launch { lens.animateTo(1f, spring(stiffness = Spring.StiffnessHigh)) }
                            animate(from.toFloat(), index.toFloat(), animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) { v, _ -> lensAt = v }
                            lens.animateTo(0f, tween(LENS_OUT_MS))
                        }
                    }
                }
            }
            .then(
                if (!magnify) {
                    Modifier
                } else {
                    Modifier.pointerInput(n, itemPx, rtl) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { at ->
                                lensAt = indexAt(at.x).toFloat()
                                scope.launch { lens.animateTo(1f, spring(stiffness = Spring.StiffnessMedium)) }
                            },
                            onDrag = { change, drag ->
                                change.consume()
                                // Unclamped: past an edge the magnifier parks there until the finger returns.
                                lensAt += (if (rtl) -drag.x else drag.x) / itemPx
                            },
                            onDragEnd = {
                                select(lensAt.coerceIn(0f, (n - 1).toFloat()).roundToInt())
                                scope.launch { lens.animateTo(0f, tween(LENS_OUT_MS)) }
                            },
                            onDragCancel = { scope.launch { lens.animateTo(0f, tween(LENS_OUT_MS)) } },
                        )
                    }
                },
            )

        Box(
            // As tall as the island plus its margins whatever the magnifier does: it overflows, it does not push.
            modifier.padding(vertical = GlassDefaults.BarMargin).height(GlassDefaults.BarHeight).optionalTestTag(spec.testTag),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.height(GlassDefaults.BarHeight).chromeGlass(blur = 20.dp, lens = GlassLens(6.dp, 9.dp), input = false).padding(horizontal = ISLAND_END_PADDING)) {
                if (selectedIndex >= 0) {
                    Box(
                        Modifier
                            .offset { IntOffset(((if (rtl) n - 1 - slide else slide) * itemPx).roundToInt(), 0) }
                            .width(GlassDefaults.ItemWidth)
                            .height(GlassDefaults.BarHeight)
                            .padding(vertical = 8.dp, horizontal = 9.dp)
                            .background(colors.text.copy(alpha = if (dark) 0.14f else 0.07f), CircleShape),
                    )
                }
                IconsRow(items, spec.selectedId, accent = false, Modifier.selectableGroup().then(gestures)) { select(it) }
                if (magnify) {
                    // An unseen copy with every glyph in the accent colour: what the magnifier shows.
                    IconsRow(items, spec.selectedId, accent = true, Modifier.clearAndSetSemantics {}.alpha(0f).glassBackdrop(accentIcons)) {}
                }
            }
            if (magnify && lens.value > LENS_VISIBLE) {
                val at = lensAt.coerceIn(0f, (n - 1).toFloat())
                val fromCentre = (at - (n - 1) / 2f) * if (rtl) -1f else 1f
                Box(
                    Modifier
                        .offset { IntOffset((fromCentre * itemPx).roundToInt(), 0) }
                        .requiredSize(GlassDefaults.MagnifierSize)
                        // Fade, never scale: scaling would change what the lens samples frame by frame.
                        .graphicsLayer { alpha = lens.value }
                        .glass(
                            accentIcons,
                            GlassStyle(
                                cornerRadius = GlassDefaults.MagnifierSize,
                                tint = Color.Transparent,
                                fallback = colors.surfaceRaised,
                                blur = 0.dp,
                                lens = GlassLens(5.dp, 8.dp),
                                border = colors.border,
                                magnification = GlassDefaults.MAGNIFICATION,
                                underlay = colors.surfaceRaised,
                            ),
                        ),
                )
            }
        }
    }

    /** A switch is a pill track with a white thumb that slides; a checkbox and a radio are the foundation's. */
    @Composable
    override fun Toggle(spec: ToggleSpec, modifier: Modifier) {
        if (spec.kind != ToggleKind.Switch) return FoundationSkin.Toggle(spec, modifier)
        val colors = StapelTheme.colors
        val interaction = remember { MutableInteractionSource() }
        val error = spec.error
        val on by animateFloatAsState(if (spec.checked) 1f else 0f, if (LocalStapelReduceMotion.current) tween(0) else spring(stiffness = Spring.StiffnessMedium))
        val track: @Composable () -> Unit = {
            Box(
                Modifier
                    .size(GlassDefaults.SwitchWidth, GlassDefaults.SwitchHeight)
                    .background(lerp(colors.border, if (spec.enabled) colors.brand else colors.textSubtle, on), CircleShape)
                    .padding(SWITCH_INSET),
                contentAlignment = Alignment.CenterStart,
            ) {
                val travel = GlassDefaults.SwitchWidth - GlassDefaults.SwitchHeight
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                Box(
                    Modifier
                        .offset { IntOffset((travel.toPx() * on * if (rtl) -1f else 1f).roundToInt(), 0) }
                        .size(GlassDefaults.SwitchHeight - SWITCH_INSET * 2)
                        .background(colors.textOnAccent, CircleShape),
                )
            }
        }
        Row(
            modifier = modifier
                .stapelTouchTarget()
                .stapelToggle(spec.kind, spec.checked, spec.indeterminate, spec.enabled, interaction, spec.onCheckedChange)
                .stapelFocusRing(interaction)
                .semantics { if (error != null) error(error) }
                .optionalTestTag(spec.testTag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3),
        ) {
            if (!spec.controlAtEnd) track()
            Column(Modifier.weight(1f, fill = spec.controlAtEnd)) {
                StapelText(spec.label, color = if (spec.enabled) colors.text else colors.textSubtle)
                spec.supporting?.let { StapelText(it, style = StapelTheme.type.bodySmall, color = colors.textMuted) }
                error?.let { StapelText(it, style = StapelTheme.type.caption, color = colors.error, modifier = Modifier.semantics { hideFromAccessibility() }) }
            }
            if (spec.controlAtEnd) track()
        }
    }

    /**
     * A segmented control that shares the width is one pill with a tinted thumb sliding to the selected
     * segment; labels stay neutral. Underlined, scrolling and icon tabs are the foundation's.
     */
    @Composable
    override fun Tabs(spec: TabsSpec, modifier: Modifier) {
        if (spec.variant != TabsVariant.Segmented || spec.scrollable || spec.icons != null || spec.items.isEmpty()) return FoundationSkin.Tabs(spec, modifier)
        val colors = StapelTheme.colors
        val dark = StapelTheme.mode == ThemeMode.Dark
        val n = spec.items.size
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val slide by animateFloatAsState(
            spec.selectedIndex.coerceIn(0, n - 1).toFloat(),
            if (LocalStapelReduceMotion.current) tween(0) else spring(stiffness = Spring.StiffnessMediumLow),
        )
        BoxWithConstraints(
            modifier.fillMaxWidth().heightIn(min = GlassDefaults.SegmentedHeight).background(colors.surfaceSunken, CircleShape).selectableGroup().optionalTestTag(spec.testTag),
        ) {
            val segment = maxWidth / n
            Box(
                Modifier
                    .matchParentSize()
                    .wrapContentWidth(Alignment.Start)
                    .offset(x = segment * (if (rtl) -slide else slide))
                    .width(segment)
                    .padding(SEGMENT_INSET)
                    .background(colors.brand.copy(alpha = if (dark) 0.55f else 0.18f), CircleShape),
            )
            Row(Modifier.fillMaxWidth().heightIn(min = GlassDefaults.SegmentedHeight), verticalAlignment = Alignment.CenterVertically) {
                spec.items.forEachIndexed { index, label ->
                    val selected = index == spec.selectedIndex
                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = GlassDefaults.SegmentedHeight)
                            .stapelTouchTarget()
                            .clip(CircleShape)
                            .selectable(selected = selected, interactionSource = interaction, indication = null, role = Role.Tab) { spec.onSelect(index) }
                            .stapelFocusRing(interaction, CircleShape)
                            .padding(horizontal = StapelTheme.spacing.s2, vertical = StapelTheme.spacing.s1),
                        contentAlignment = Alignment.Center,
                    ) {
                        StapelText(label, style = StapelTheme.type.label, color = if (selected) colors.text else colors.textMuted, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }

    @Composable
    private fun IconsRow(items: List<NavigationItemSpec>, selectedId: String?, accent: Boolean, modifier: Modifier, onSelect: (Int) -> Unit) {
        val colors = StapelTheme.colors
        Row(modifier.height(GlassDefaults.BarHeight)) {
            items.forEachIndexed { index, item ->
                val selected = item.id == selectedId
                val semantics = if (accent) {
                    Modifier
                } else {
                    // The gestures live on the row; an item is its name, its state and its action.
                    Modifier.semantics(mergeDescendants = true) {
                        role = Role.Tab
                        this.selected = selected
                        text = AnnotatedString(item.label)
                        onClick(item.label) {
                            onSelect(index)
                            true
                        }
                    }
                }
                Box(Modifier.width(GlassDefaults.ItemWidth).fillMaxHeight().then(semantics), contentAlignment = Alignment.Center) {
                    val icon: @Composable () -> Unit = { StapelIconView(item.icon, null, tint = if (accent || selected) colors.brand else colors.textMuted) }
                    val badge = item.badge
                    if (badge != null && !accent) FoundationSkin.Badge(badge, Modifier, icon) else icon()
                }
            }
        }
    }
}

/** Chrome surface: glass over the host's backdrop, or the same shape opaque. [input] surfaces are a little clearer. */
@Composable
private fun Modifier.chromeGlass(blur: Dp, lens: GlassLens, input: Boolean): Modifier {
    val colors = StapelTheme.colors
    val dark = StapelTheme.mode == ThemeMode.Dark
    val backdrop = LocalGlassBackdrop.current
    if (backdrop == null) return background(colors.surfaceRaised, CircleShape)
    val alpha = when {
        input -> if (dark) 0.62f else 0.55f
        else -> if (dark) 0.64f else 0.56f
    }
    return glass(
        backdrop,
        GlassStyle(
            cornerRadius = FULL_RADIUS,
            tint = colors.surfaceRaised.copy(alpha = alpha),
            fallback = colors.surfaceRaised,
            blur = blur,
            lens = lens,
            border = if (input) Color.Unspecified else colors.border,
        ),
    )
}

private const val DISABLED_ALPHA = 0.5f
private const val HALO_ALPHA = 0.6f
private const val HALO_SQUEEZE = 41.5f / 44f
private const val LENS_OUT_MS = 130
private const val LENS_VISIBLE = 0.001f
private val ISLAND_END_PADDING = 8.dp
private val SWITCH_INSET = 4.dp
private val SEGMENT_INSET = 4.dp
private val FULL_RADIUS = 1000.dp
