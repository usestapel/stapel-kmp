package stapel.ui.glass

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.heading
import stapel.ui.skin.TopBarSpec
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.testTag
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

    /** Width of the oval behind the selected destination, at the full [ItemWidth]. */
    public val HighlightWidth: Dp = 56.dp

    /** Height of the oval behind the selected destination. */
    public val HighlightHeight: Dp = 42.dp

    /** Width of the oval magnifier, at the full [ItemWidth]: the highlight's proportions, one destination enlarged. */
    public val MagnifierWidth: Dp = 84.dp

    /** Height of the oval magnifier (it pokes out of the island). */
    public val MagnifierHeight: Dp = 64.dp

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

    /** Gap between the navigation island and the action island beside it. */
    public val ActionGap: Dp = 10.dp

    /** Glyph size of the action island. */
    public val ActionGlyph: Dp = 30.dp

    /** Least height of the floating top bar's title pill (and of its buttons' row). */
    public val TitleHeight: Dp = 46.dp
}

/** Floating chrome over one captured content area. */
public object GlassChrome : SkinChrome {
    /** Always true: the island floats. */
    override val floatingNavigation: Boolean get() = true

    /** Always true: top bars are glass buttons and a title pill over the content. */
    override val floatingTopBar: Boolean get() = true

    /** One backdrop for this content area: provided as [LocalGlassBackdrop], captured through the modifier. */
    @Composable
    override fun Host(content: @Composable (contentArea: Modifier) -> Unit) {
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) { content(Modifier.glassBackdrop(backdrop)) }
    }

    /** Glass of [shape]'s corner radius over the host's backdrop (opaque where there is none). */
    @Composable
    override fun Surface(shape: Shape, modifier: Modifier, content: @Composable () -> Unit) {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        var radius by remember { mutableStateOf(0.dp) }
        Box(
            modifier
                .onSizeChanged { size ->
                    val outline = shape.createOutline(Size(size.width.toFloat(), size.height.toFloat()), direction, density)
                    val px = when (outline) {
                        is Outline.Rounded -> outline.roundRect.topLeftCornerRadius.x
                        is Outline.Generic -> 0f
                        is Outline.Rectangle -> 0f
                    }
                    radius = with(density) { px.toDp() }
                }
                .chromeGlass(blur = 24.dp, lens = GlassLens(8.dp, 14.dp), input = true, radius = radius, hairline = true),
        ) { content() }
    }
}

/**
 * The glass skin: chrome is glass, content stays flat. The navigation bar is a floating island as wide
 * as its destinations (a neutral oval slides to the selected one; dragging along it, or a long press,
 * raises an oval magnifier that follows the finger and selects on release) and icon buttons are round glass discs; every other slot is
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

    /**
     * Over a glass host the bar floats: no row of its own, the navigation and actions as round glass
     * buttons and the avatar, title and line under it in one glass pill, the content passing under all
     * three. Without a backdrop (hosted bare, or inside the captured content) and for the large variant it
     * is the foundation's docked bar.
     */
    @Composable
    override fun TopBar(spec: TopBarSpec, modifier: Modifier) {
        if (LocalGlassBackdrop.current == null || spec.collapsedFraction != null) return FoundationSkin.TopBar(spec, modifier)
        val colors = StapelTheme.colors
        Row(
            modifier
                .fillMaxWidth()
                .optionalTestTag(spec.testTag)
                .graphicsLayer { alpha = spec.contentAlpha.coerceIn(0f, 1f) }
                .padding(horizontal = StapelTheme.spacing.s2, vertical = BAR_VERTICAL_PADDING),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BAR_GAP),
        ) {
            spec.navigation?.let { IconButton(it, Modifier) }
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = GlassDefaults.TitleHeight)
                    .chromeGlass(blur = 18.dp, lens = GlassLens(6.dp, 9.dp), input = false, radius = TITLE_RADIUS)
                    .padding(start = if (spec.avatar != null) 2.dp else 16.dp, end = 16.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                spec.avatar?.let {
                    Avatar(it, Modifier)
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                    StapelText(spec.title, Modifier.semantics { heading() }, style = StapelTheme.type.title, color = colors.text)
                    spec.subtitle?.let { StapelText(it, style = StapelTheme.type.caption, color = colors.textMuted) }
                }
            }
            spec.actions.forEach { IconButton(it, Modifier) }
        }
    }

    /**
     * The floating island: icons only, an oval sliding to the selected one, an oval magnifier while a finger
     * (or a pressed mouse) drags along it; with [NavigationSpec.action] a round island of the same height
     * beside it.
     *
     * Every destination is its own hit target and accessibility node (`Role.Tab`, selected, its label,
     * a click action): a tap or an accessibility click selects it. The drag lives on the row: it starts
     * when the pointer moves along the island or rests on it for a long press, the magnifier follows the
     * pointer across destinations, a release selects the one under it and a cancelled gesture selects
     * nothing, as does a release well above or below the island or over the action. Destinations are
     * [GlassDefaults.ItemWidth] wide, narrower where the island would not fit.
     *
     * The bar measures its room by subcomposition, so it cannot be measured with intrinsics.
     */
    @Composable
    override fun NavigationBar(spec: NavigationSpec, modifier: Modifier) {
        BoxWithConstraints(
            // As tall as the island plus its margins whatever the magnifier does: it overflows, it does not push.
            modifier.padding(vertical = GlassDefaults.BarMargin).height(GlassDefaults.BarHeight).optionalTestTag(spec.testTag),
        ) {
            val beside = if (spec.action == null) 0.dp else GlassDefaults.ActionGap + GlassDefaults.BarHeight
            val room = (maxWidth - ISLAND_END_PADDING * 2 - beside) / spec.items.size.coerceAtLeast(1)
            val itemWidth = room.coerceIn(0.dp, GlassDefaults.ItemWidth)
            Row(horizontalArrangement = Arrangement.spacedBy(GlassDefaults.ActionGap), verticalAlignment = Alignment.CenterVertically) {
                TabsIsland(spec, itemWidth)
                spec.action?.let { ActionIsland(it) }
            }
        }
    }

    @Composable
    private fun TabsIsland(spec: NavigationSpec, itemWidth: Dp) {
        val colors = StapelTheme.colors
        val dark = StapelTheme.mode == ThemeMode.Dark
        val items = spec.items
        val n = items.size.coerceAtLeast(1)
        val selectedIndex = items.indexOfFirst { it.id == spec.selectedId }
        val itemPx = with(LocalDensity.current) { itemWidth.toPx() }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val still = LocalStapelReduceMotion.current
        val current by rememberUpdatedState(spec)
        // Narrowed with the destinations, each oval keeps its proportions.
        val highlightWidth = (itemWidth - (GlassDefaults.ItemWidth - GlassDefaults.HighlightWidth)).coerceAtLeast(0.dp)
        val highlightHeight = highlightWidth * (GlassDefaults.HighlightHeight / GlassDefaults.HighlightWidth)
        val magnifierWidth = (itemWidth + (GlassDefaults.MagnifierWidth - GlassDefaults.ItemWidth)).coerceAtLeast(0.dp)
        val magnifierHeight = magnifierWidth * (GlassDefaults.MagnifierHeight / GlassDefaults.MagnifierWidth)
        val scope = rememberCoroutineScope()
        val magnify = LocalGlassBackdrop.current != null && glassSupport != GlassSupport.None
        val slide by animateFloatAsState(selectedIndex.coerceAtLeast(0).toFloat(), if (still) tween(0) else spring(stiffness = Spring.StiffnessMediumLow))
        val magnifier = remember(scope, still) { IslandMagnifier(scope, still) }
        val accentIcons = rememberGlassBackdrop()

        fun selected(): Int = current.items.indexOfFirst { it.id == current.selectedId }
        fun select(index: Int) {
            val item = current.items.getOrNull(index) ?: return
            val from = selected()
            current.onSelect(item.id)
            if (magnify && from >= 0 && from != index) magnifier.ride(from, index)
        }
        val drag = if (!magnify) {
            Modifier
        } else {
            Modifier.pointerInput(n, itemPx, rtl, magnifier) {
                // Destination units along the reading direction, a whole number at a destination's centre.
                fun unitsAt(x: Float): Float = (if (rtl) n * itemPx - x else x) / itemPx - 0.5f
                detectIslandDrag(
                    onStart = { x, held -> magnifier.grab(unitsAt(x), held, last = n - 1) },
                    onMove = { x -> magnifier.follow(unitsAt(x)) },
                    onRelease = { at ->
                        // Dragged clearly off the island, or onto the action beside it: nothing is chosen.
                        val height = size.height.toFloat()
                        val along = if (rtl) n * itemPx - at.x else at.x
                        val actionStart = n * itemPx + (ISLAND_END_PADDING + GlassDefaults.ActionGap).toPx()
                        val onAction = current.action != null && at.y in 0f..height &&
                            along in actionStart..actionStart + GlassDefaults.BarHeight.toPx()
                        if (onAction || at.y < -height || at.y > 2 * height) {
                            magnifier.settle(selected().coerceAtLeast(0))
                        } else {
                            val target = magnifier.nearest
                            magnifier.settle(target)
                            val item = current.items.getOrNull(target)
                            if (item != null && (target != selected() || item.opensMenu)) current.onSelect(item.id)
                        }
                    },
                    onCancel = { magnifier.settle(selected().coerceAtLeast(0)) },
                )
            }
        }

        // From the island's centre along the reading direction (`Modifier.offset` mirrors it in RTL).
        fun offsetOf(units: Float): Int = ((units - (n - 1) / 2f) * itemPx).roundToInt()
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.height(GlassDefaults.BarHeight).chromeGlass(blur = 20.dp, lens = GlassLens(6.dp, 9.dp), input = false).padding(horizontal = ISLAND_END_PADDING),
                contentAlignment = Alignment.Center,
            ) {
                if (selectedIndex >= 0) {
                    Box(
                        Modifier
                            .offset { IntOffset(offsetOf(slide), 0) }
                            .size(highlightWidth, highlightHeight)
                            .testTag(HIGHLIGHT_TAG)
                            .background(colors.text.copy(alpha = if (dark) 0.14f else 0.07f), CircleShape),
                    )
                }
                IconsRow(items, spec.selectedId, itemWidth, accent = false, Modifier.selectableGroup().then(drag)) { select(it) }
                if (magnify) {
                    // An unseen copy with every glyph in the accent colour: what the magnifier shows.
                    IconsRow(items, spec.selectedId, itemWidth, accent = true, Modifier.clearAndSetSemantics {}.alpha(0f).glassBackdrop(accentIcons)) {}
                }
            }
            if (magnify && magnifier.shown) {
                Box(
                    Modifier
                        .offset { IntOffset(offsetOf(magnifier.at.coerceIn(0f, (n - 1).toFloat())), 0) }
                        .requiredSize(magnifierWidth, magnifierHeight)
                        .testTag(MAGNIFIER_TAG)
                        // Fade, never scale: scaling would change what the lens samples frame by frame.
                        .graphicsLayer { alpha = magnifier.visibility }
                        .glass(
                            accentIcons,
                            GlassStyle(
                                cornerRadius = FULL_RADIUS,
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

    /** The round island beside the navigation: one action, as tall as the island. */
    @Composable
    private fun ActionIsland(action: IconButtonSpec) {
        val colors = StapelTheme.colors
        val interaction = remember { MutableInteractionSource() }
        Box(
            Modifier
                .size(GlassDefaults.BarHeight)
                .alpha(if (action.enabled) 1f else DISABLED_ALPHA)
                .chromeGlass(blur = 20.dp, lens = GlassLens(6.dp, 9.dp), input = false)
                .clip(CircleShape)
                .clickable(interactionSource = interaction, indication = null, enabled = action.enabled, role = Role.Button, onClick = action.onClick)
                .stapelFocusRing(interaction, CircleShape)
                .semantics { contentDescription = action.contentDescription }
                .optionalTestTag(action.testTag),
            contentAlignment = Alignment.Center,
        ) {
            val tint = if (action.tone == StapelTone.Neutral) colors.text else colors.status(action.tone).base
            StapelIconView(action.icon, null, tint = tint, modifier = Modifier.size(GlassDefaults.ActionGlyph))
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
    private fun IconsRow(items: List<NavigationItemSpec>, selectedId: String?, itemWidth: Dp, accent: Boolean, modifier: Modifier, onSelect: (Int) -> Unit) {
        val colors = StapelTheme.colors
        Row(modifier.height(GlassDefaults.BarHeight)) {
            items.forEachIndexed { index, item ->
                val selected = item.id == selectedId
                val target = if (accent) {
                    Modifier
                } else {
                    // Each destination is its own hit target and node: name, state, role and click action.
                    val interaction = remember { MutableInteractionSource() }
                    Modifier
                        .clip(CircleShape)
                        .selectable(selected = selected, interactionSource = interaction, indication = null, role = Role.Tab) { onSelect(index) }
                        .stapelFocusRing(interaction, CircleShape)
                        .semantics { text = AnnotatedString(item.label) }
                        .optionalTestTag(item.testTag)
                }
                Box(Modifier.width(itemWidth).fillMaxHeight().then(target), contentAlignment = Alignment.Center) {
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
private fun Modifier.chromeGlass(blur: Dp, lens: GlassLens, input: Boolean, radius: Dp = FULL_RADIUS, hairline: Boolean = !input): Modifier {
    val colors = StapelTheme.colors
    val dark = StapelTheme.mode == ThemeMode.Dark
    val backdrop = LocalGlassBackdrop.current
    if (backdrop == null) {
        val shape = RoundedCornerShape(radius)
        val filled = background(colors.surfaceRaised, shape)
        return if (hairline && input) filled.border(HAIRLINE, colors.border, shape) else filled
    }
    val alpha = when {
        input -> if (dark) 0.62f else 0.55f
        else -> if (dark) 0.64f else 0.56f
    }
    return glass(
        backdrop,
        GlassStyle(
            cornerRadius = radius,
            tint = colors.surfaceRaised.copy(alpha = alpha),
            fallback = colors.surfaceRaised,
            blur = blur,
            lens = lens,
            border = if (hairline) colors.border else Color.Unspecified,
        ),
    )
}

private const val DISABLED_ALPHA = 0.5f
private const val HALO_ALPHA = 0.6f
private const val HALO_SQUEEZE = 41.5f / 44f
private val ISLAND_END_PADDING = 8.dp
private val SWITCH_INSET = 4.dp
private val SEGMENT_INSET = 4.dp
private val FULL_RADIUS = 1000.dp
private val HAIRLINE = 0.5.dp
private val TITLE_RADIUS = 24.dp
private val BAR_GAP = 6.dp
private val BAR_VERTICAL_PADDING = 6.dp
