@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import stapel.i18n.CoreUiStrings
import stapel.ui.skin.AvatarSize
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.skin.LocalStapelTopChromeInset
import stapel.ui.skin.SkinChromeKey
import stapel.ui.skin.PagerIndicatorSpec
import stapel.ui.skin.SelectSpec
import stapel.ui.skin.SkeletonShape
import stapel.ui.skin.AvatarSpec
import stapel.ui.skin.BadgeEmphasis
import stapel.ui.skin.BadgePlacement
import stapel.ui.skin.BadgeSize
import stapel.ui.skin.BadgeSpec
import stapel.ui.skin.BannerSpec
import stapel.ui.skin.ChipKind
import stapel.ui.skin.ChipSpec
import stapel.ui.skin.ListItemAccessory
import stapel.ui.skin.ListItemMedia
import stapel.ui.skin.ListItemValue
import stapel.ui.skin.NavigationItemSpec
import stapel.ui.skin.NavigationSpec
import stapel.ui.skin.PullToRefreshSpec
import stapel.ui.skin.ToggleKind
import stapel.ui.skin.ToggleSpec
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.CodeFieldSpec
import stapel.ui.skin.ChipGroupLayout
import stapel.ui.skin.ChipGroupSpec
import stapel.ui.skin.MenuItemSpec
import stapel.ui.skin.MenuSpec
import stapel.ui.skin.StepperSpec
import stapel.ui.skin.ControlSize
import stapel.ui.skin.DialogActionsLayout
import stapel.ui.skin.DialogHeaderAlignment
import stapel.ui.skin.DialogIcon
import stapel.ui.skin.DialogSpec
import stapel.ui.skin.ElevationStep
import stapel.ui.skin.IconButtonSpec
import stapel.ui.skin.ListItemSpec
import stapel.ui.skin.ProgressKind
import stapel.ui.skin.ProgressSpec
import stapel.ui.skin.SurfaceSpec
import stapel.ui.skin.SurfaceTone
import stapel.ui.skin.TextFieldKind
import stapel.ui.skin.TextFieldSpec
import stapel.ui.skin.TabsSpec
import stapel.ui.skin.TabsVariant
import stapel.ui.skin.TopBarSpec
import stapel.runtime.Tracking
import stapel.runtime.Untracked

/** A button through the skin ([ButtonSpec] lists the duties); [event] is what a click records (every wrapper with a handler takes one). */
@Composable
public fun StapelButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: ButtonVariant = ButtonVariant.Primary,
    size: ControlSize = ControlSize.Regular,
    enabled: Boolean = true,
    loading: Boolean = false,
    gatedReason: String? = null,
    leadingIcon: StapelIcon? = null,
    fillWidth: Boolean = false,
    testTag: String? = null,
    event: Tracking,
) {
    StapelTheme.skin.Button(ButtonSpec(label, onClick, variant, size, enabled, loading, gatedReason, leadingIcon, fillWidth, testTag, event), modifier)
}

/** An icon-only button through the skin; [contentDescription] is its accessible name. */
@Composable
public fun StapelIconButton(
    icon: StapelIcon,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: StapelTone = StapelTone.Neutral,
    testTag: String? = null,
    event: Tracking,
) {
    StapelTheme.skin.IconButton(IconButtonSpec(icon, contentDescription, onClick, enabled, tone, testTag, event), modifier)
}

/**
 * A text field through the skin ([TextFieldSpec] lists the duties); [event] is what an edit records (once,
 * when focus leaves the changed field; never the text) and the field's identity.
 */
@Composable
public fun StapelTextField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    kind: TextFieldKind = TextFieldKind.Text,
    placeholder: String? = null,
    supportingText: String? = null,
    error: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    leadingIcon: StapelIcon? = null,
    suffix: String? = null,
    trailingAction: IconButtonSpec? = null,
    imeAction: ImeAction = ImeAction.Default,
    onImeAction: (() -> Unit)? = null,
    autofill: ContentType? = null,
    minLines: Int = 1,
    maxLines: Int = 1,
    testTag: String? = null,
    loading: Boolean = false,
    clearLabel: String? = if (kind == TextFieldKind.Search) stapelString(CoreUiStrings.Clear) else null,
    inputTransformation: InputTransformation? = null,
    outputTransformation: OutputTransformation? = null,
    event: Tracking,
) {
    StapelTheme.skin.TextField(
        TextFieldSpec(
            state, label, kind, placeholder, supportingText, error, enabled, readOnly, leadingIcon, suffix, trailingAction,
            imeAction, onImeAction, autofill, minLines, maxLines, testTag, loading, clearLabel, inputTransformation, outputTransformation, event,
        ),
        modifier,
    )
}

/** A text field without an event: records nothing, tagged only by [testTag]. */
@Deprecated("Name the field's event: StapelTextField(…, event = …)")
@Composable
public fun StapelTextField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    kind: TextFieldKind = TextFieldKind.Text,
    placeholder: String? = null,
    supportingText: String? = null,
    error: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    leadingIcon: StapelIcon? = null,
    suffix: String? = null,
    trailingAction: IconButtonSpec? = null,
    imeAction: ImeAction = ImeAction.Default,
    onImeAction: (() -> Unit)? = null,
    autofill: ContentType? = null,
    minLines: Int = 1,
    maxLines: Int = 1,
    testTag: String? = null,
    loading: Boolean = false,
    clearLabel: String? = if (kind == TextFieldKind.Search) stapelString(CoreUiStrings.Clear) else null,
    inputTransformation: InputTransformation? = null,
    outputTransformation: OutputTransformation? = null,
) {
    StapelTheme.skin.TextField(
        TextFieldSpec(
            state, label, kind, placeholder, supportingText, error, enabled, readOnly, leadingIcon, suffix, trailingAction,
            imeAction, onImeAction, autofill, minLines, maxLines, testTag, loading, clearLabel, inputTransformation, outputTransformation,
            stapel.ui.skin.NoInteraction,
        ),
        modifier,
    )
}

/** A fixed-length numeric code field through the skin. */
@Composable
public fun StapelCodeField(
    state: TextFieldState,
    length: Int,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    enabled: Boolean = true,
    onComplete: ((String) -> Unit)? = null,
    testTag: String? = null,
    inputTransformation: InputTransformation? = null,
) {
    StapelTheme.skin.CodeField(CodeFieldSpec(state, length, label, error, enabled, onComplete, testTag, inputTransformation), modifier)
}

/**
 * A dialog through the skin; the surface (sheet on a phone, modal otherwise) comes from the layout.
 *
 * @param dismissLabel the accessible label of the dismiss affordance (i18n copy).
 * @param icon a hero glyph above the title.
 * @param headerAlignment where the glyph and the title sit.
 * @param actions the buttons, the main action first, laid out by [actionsLayout].
 */
@Composable
public fun StapelDialog(
    onDismiss: () -> Unit,
    dismissLabel: String = stapelString(CoreUiStrings.Close),
    title: String? = null,
    accessibleName: String? = null,
    dismissible: Boolean = true,
    footer: (@Composable () -> Unit)? = null,
    testTag: String? = null,
    icon: DialogIcon? = null,
    headerAlignment: DialogHeaderAlignment = DialogHeaderAlignment.Start,
    actions: List<ButtonSpec> = emptyList(),
    actionsLayout: DialogActionsLayout = DialogActionsLayout.End,
    content: @Composable () -> Unit,
) {
    StapelTheme.skin.Dialog(
        DialogSpec(
            onDismiss, StapelTheme.layout.dialogSurface, title, accessibleName, dismissLabel, dismissible, footer, testTag,
            icon, headerAlignment, actions, actionsLayout,
        ),
        content,
    )
}

/** An inline message through the skin. */
@Composable
public fun StapelBanner(
    tone: StapelTone,
    message: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    detail: String? = null,
    action: ButtonSpec? = null,
    onDismiss: (() -> Unit)? = null,
    testTag: String? = null,
) {
    StapelTheme.skin.Banner(BannerSpec(tone, message, title, detail, action, onDismiss, null, testTag), modifier)
}

/** A container through the skin: static content, no handler (so no event). */
@Composable
public fun StapelSurface(
    modifier: Modifier = Modifier,
    tone: SurfaceTone = SurfaceTone.Raised,
    elevation: ElevationStep = ElevationStep.None,
    bordered: Boolean = false,
    testTag: String? = null,
    content: @Composable () -> Unit,
) {
    StapelTheme.skin.Surface(SurfaceSpec(tone, elevation, bordered, testTag), modifier, content)
}

/** A container through the skin that is one button: [onClick] with the [event] it records. */
@Composable
public fun StapelSurface(
    modifier: Modifier = Modifier,
    tone: SurfaceTone = SurfaceTone.Raised,
    elevation: ElevationStep = ElevationStep.None,
    bordered: Boolean = false,
    onClick: (() -> Unit)?,
    testTag: String? = null,
    event: Tracking,
    content: @Composable () -> Unit,
) {
    StapelTheme.skin.Surface(SurfaceSpec(tone, elevation, bordered, onClick, testTag, event), modifier, content)
}

/** A list row through the skin ([ListItemSpec] lists the duties): static content, no handler (so no event). */
@Composable
public fun StapelListItem(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    overline: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    testTag: String? = null,
    media: ListItemMedia? = null,
    value: ListItemValue? = null,
    accessory: ListItemAccessory? = null,
    headlineMaxLines: Int = Int.MAX_VALUE,
    supportingMaxLines: Int = Int.MAX_VALUE,
) {
    StapelTheme.skin.ListItem(
        ListItemSpec(
            headline, supporting, overline, leading, trailing, selected, enabled, testTag, media, value, accessory,
            headlineMaxLines, supportingMaxLines,
        ),
        modifier,
    )
}

/** A list row through the skin that is a button, or a toggle row: [onClick] with the [event] it records. */
@Composable
public fun StapelListItem(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    overline: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)?,
    selected: Boolean = false,
    enabled: Boolean = true,
    testTag: String? = null,
    media: ListItemMedia? = null,
    value: ListItemValue? = null,
    accessory: ListItemAccessory? = null,
    headlineMaxLines: Int = Int.MAX_VALUE,
    supportingMaxLines: Int = Int.MAX_VALUE,
    event: Tracking,
) {
    StapelTheme.skin.ListItem(
        ListItemSpec(
            headline, supporting, overline, leading, trailing, onClick, selected, enabled, testTag, media, value, accessory,
            headlineMaxLines, supportingMaxLines, event,
        ),
        modifier,
    )
}

/** A top bar through the skin ([TopBarSpec] lists the duties; `StapelPage` drives [collapsedFraction]). */
@Composable
public fun StapelTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigation: IconButtonSpec? = null,
    actions: List<IconButtonSpec> = emptyList(),
    testTag: String? = null,
    subtitle: String? = null,
    collapsedFraction: Float? = null,
    avatar: AvatarSpec? = null,
    contentAlpha: Float = 1f,
) {
    StapelTheme.skin.TopBar(TopBarSpec(title, navigation, actions, testTag, subtitle, collapsedFraction, avatar, contentAlpha), modifier)
}

/** Tabs or a segmented control through the skin ([TabsSpec] lists the duties). */
@Composable
public fun StapelTabs(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    variant: TabsVariant = TabsVariant.Tabs,
    testTag: String? = null,
    icons: List<StapelIcon>? = null,
    iconOnly: Boolean = false,
    scrollable: Boolean = false,
    event: Tracking,
) {
    StapelTheme.skin.Tabs(TabsSpec(items, selectedIndex, onSelect, variant, testTag, icons, iconOnly, scrollable, event), modifier)
}

/** A switch, checkbox or radio with its label through the skin ([ToggleSpec] lists the duties). */
@Composable
public fun StapelToggle(
    kind: ToggleKind,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    supporting: String? = null,
    indeterminate: Boolean = false,
    error: String? = null,
    controlAtEnd: Boolean = kind == ToggleKind.Switch,
    testTag: String? = null,
    event: Tracking,
) {
    StapelTheme.skin.Toggle(ToggleSpec(kind, checked, onCheckedChange, label, enabled, testTag, supporting, indeterminate, error, controlAtEnd, event), modifier)
}

/** A chip through the skin ([ChipSpec] lists the duties): a status label or a removable one, no click handler (so no event). */
@Composable
public fun StapelChip(
    label: String,
    modifier: Modifier = Modifier,
    kind: ChipKind = ChipKind.Choice,
    selected: Boolean = false,
    tone: StapelTone = StapelTone.Neutral,
    leadingIcon: StapelIcon? = null,
    onRemove: (() -> Unit)? = null,
    removeLabel: String? = if (onRemove != null) stapelString(CoreUiStrings.Remove) else null,
    enabled: Boolean = true,
    size: ControlSize = ControlSize.Regular,
    testTag: String? = null,
) {
    StapelTheme.skin.Chip(ChipSpec(label, kind, selected, tone, testTag, leadingIcon, onRemove, removeLabel, enabled, size), modifier)
}

/** A clickable chip through the skin: [onClick] with the [event] it records. */
@Composable
public fun StapelChip(
    label: String,
    modifier: Modifier = Modifier,
    kind: ChipKind = ChipKind.Choice,
    selected: Boolean = false,
    onClick: (() -> Unit)?,
    tone: StapelTone = StapelTone.Neutral,
    leadingIcon: StapelIcon? = null,
    onRemove: (() -> Unit)? = null,
    removeLabel: String? = if (onRemove != null) stapelString(CoreUiStrings.Remove) else null,
    enabled: Boolean = true,
    size: ControlSize = ControlSize.Regular,
    testTag: String? = null,
    event: Tracking,
) {
    StapelTheme.skin.Chip(ChipSpec(label, kind, selected, onClick, tone, testTag, leadingIcon, onRemove, removeLabel, enabled, size, event), modifier)
}

/** An avatar through the skin ([AvatarSpec] lists the content ladder and duties): a picture, no handler (so no event). */
@Composable
public fun StapelAvatar(
    contentDescription: String,
    modifier: Modifier = Modifier,
    initials: String? = avatarInitials(contentDescription),
    size: AvatarSize = AvatarSize.Medium,
    icon: StapelIcon? = null,
    image: String? = null,
    badge: BadgeSpec? = null,
    badgePlacement: BadgePlacement = BadgePlacement.BottomEnd,
    testTag: String? = null,
) {
    StapelTheme.skin.Avatar(AvatarSpec(initials, contentDescription, size, icon, image, badge, badgePlacement, testTag), modifier)
}

/** An avatar that is a button: [onClick] with the [event] it records. */
@Composable
public fun StapelAvatar(
    contentDescription: String,
    modifier: Modifier = Modifier,
    initials: String? = avatarInitials(contentDescription),
    size: AvatarSize = AvatarSize.Medium,
    icon: StapelIcon? = null,
    image: String? = null,
    badge: BadgeSpec? = null,
    badgePlacement: BadgePlacement = BadgePlacement.BottomEnd,
    onClick: (() -> Unit)?,
    testTag: String? = null,
    event: Tracking,
) {
    StapelTheme.skin.Avatar(AvatarSpec(initials, contentDescription, size, icon, image, badge, badgePlacement, onClick, testTag, event), modifier)
}

/** An avatar drawn from its [spec] (one a screen published, a row's media) through the skin. */
@Composable
public fun StapelAvatar(spec: AvatarSpec, modifier: Modifier = Modifier) {
    StapelTheme.skin.Avatar(spec, modifier)
}

/**
 * A badge through the skin ([BadgeSpec] lists the duties): on [content] when given, standalone
 * (a count in a row, a dot in a header) otherwise.
 */
@Composable
public fun StapelBadge(
    modifier: Modifier = Modifier,
    count: Int? = null,
    contentDescription: String? = null,
    tone: StapelTone = StapelTone.Error,
    size: BadgeSize = BadgeSize.Medium,
    emphasis: BadgeEmphasis = BadgeEmphasis.Solid,
    max: Int = 99,
    icon: StapelIcon? = null,
    testTag: String? = null,
    content: @Composable () -> Unit = {},
) {
    StapelTheme.skin.Badge(BadgeSpec(count, contentDescription, testTag, tone, size, emphasis, max, icon), modifier, content)
}

/** Pull-to-refresh around [content] through the skin ([PullToRefreshSpec] lists the duties). */
@Composable
public fun StapelPullToRefresh(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    label: String = stapelString(CoreUiStrings.Refresh),
    modifier: Modifier = Modifier,
    testTag: String? = null,
    event: Tracking,
    content: @Composable () -> Unit,
) {
    StapelTheme.skin.PullToRefresh(PullToRefreshSpec(refreshing, onRefresh, label, testTag, event), modifier, content)
}

/** The phone primary navigation through the skin (the shell draws it; apps without the shell call this). */
@Composable
public fun StapelNavigationBar(
    items: List<NavigationItemSpec>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    testTag: String? = null,
    action: IconButtonSpec? = null,
    event: Tracking,
) {
    StapelTheme.skin.NavigationBar(NavigationSpec(items, selectedId, onSelect, testTag, action, event), modifier)
}

/** The phone primary navigation drawn from its [spec] (a host that builds the spec itself, the shell). */
@Composable
public fun StapelNavigationBar(spec: NavigationSpec, modifier: Modifier = Modifier) {
    StapelTheme.skin.NavigationBar(spec, modifier)
}

/** The tablet / desktop primary navigation drawn from its [spec]. */
@Composable
public fun StapelNavigationRail(spec: NavigationSpec, modifier: Modifier = Modifier) {
    StapelTheme.skin.NavigationRail(spec, modifier)
}

/** The tablet / desktop primary navigation through the skin. */
@Composable
public fun StapelNavigationRail(
    items: List<NavigationItemSpec>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    testTag: String? = null,
    action: IconButtonSpec? = null,
    event: Tracking,
) {
    StapelTheme.skin.NavigationRail(NavigationSpec(items, selectedId, onSelect, testTag, action, event), modifier)
}

/** A progress indicator through the skin ([ProgressSpec] lists the duties). */
@Composable
public fun StapelProgress(
    kind: ProgressKind = ProgressKind.Spinner,
    modifier: Modifier = Modifier,
    label: String? = null,
    fraction: Float? = null,
    testTag: String? = null,
    skeleton: SkeletonShape = SkeletonShape.Text,
    lines: Int = 1,
) {
    StapelTheme.skin.Progress(ProgressSpec(kind, label, fraction, testTag, skeleton, lines), modifier)
}

/** A select field through the skin; [StapelSelect] pairs it with a [PickerSheet]. */
@Composable
public fun StapelSelectField(
    label: String,
    value: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    supportingText: String? = null,
    error: String? = null,
    enabled: Boolean = true,
    leadingIcon: StapelIcon? = null,
    testTag: String? = null,
    event: Tracking,
) {
    StapelTheme.skin.Select(SelectSpec(label, value, onClick, placeholder, supportingText, error, enabled, leadingIcon, testTag, event), modifier)
}

/** Page dots through the skin ([PagerIndicatorSpec] lists the duties): they only show the position (no handler, so no event). */
@Composable
public fun StapelPagerIndicator(
    count: Int,
    current: Int,
    description: String,
    modifier: Modifier = Modifier,
    maxDots: Int = 7,
    testTag: String? = null,
) {
    StapelTheme.skin.PagerIndicator(PagerIndicatorSpec(count, current, description, maxDots, testTag), modifier)
}

/** Page dots that are buttons: [onSelect] with the [event] it records (with `index`). */
@Composable
public fun StapelPagerIndicator(
    count: Int,
    current: Int,
    description: String,
    modifier: Modifier = Modifier,
    onSelect: ((Int) -> Unit)?,
    dotLabel: ((Int) -> String)? = null,
    maxDots: Int = 7,
    testTag: String? = null,
    event: Tracking,
) {
    StapelTheme.skin.PagerIndicator(PagerIndicatorSpec(count, current, description, onSelect, dotLabel, maxDots, testTag, event), modifier)
}

/**
 * An action menu through the skin, anchored to [anchor] ([MenuSpec] lists the duties); the caller
 * owns [expanded]. [StapelOverflowMenu] is the common "more" button with its own state.
 */
@Composable
public fun StapelMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    items: List<MenuItemSpec>,
    label: String,
    modifier: Modifier = Modifier,
    testTag: String? = null,
    anchor: @Composable () -> Unit,
) {
    StapelTheme.skin.Menu(MenuSpec(expanded, onDismiss, items, label, testTag), modifier, anchor)
}

/**
 * A "more" icon button named [label] that opens a [StapelMenu] of [items] (titled [label] too).
 *
 * @param buttonTestTag test tag of the icon button; the menu pane gets [testTag].
 */
@Composable
public fun StapelOverflowMenu(
    items: List<MenuItemSpec>,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    testTag: String? = null,
    buttonTestTag: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    StapelMenu(expanded, { expanded = false }, items, label, modifier, testTag) {
        StapelTheme.skin.IconButton(IconButtonSpec(StapelIconIds.More, label, { expanded = true }, enabled = enabled, testTag = buttonTestTag, event = Untracked.unmarked("opens the menu; its items record")), Modifier)
    }
}

/** A quantity stepper through the skin ([StepperSpec] lists the duties); the button names are the caller's copy. */
@Composable
public fun StapelStepper(
    value: Int,
    onValueChange: (Int) -> Unit,
    label: String,
    decrementLabel: String,
    incrementLabel: String,
    modifier: Modifier = Modifier,
    min: Int = 0,
    max: Int = Int.MAX_VALUE,
    step: Int = 1,
    valueText: String? = null,
    enabled: Boolean = true,
    testTag: String? = null,
    event: Tracking,
) {
    StapelTheme.skin.Stepper(StepperSpec(value, onValueChange, label, decrementLabel, incrementLabel, min, max, step, valueText, enabled, testTag, event), modifier)
}

/** A group of chips through the skin ([ChipGroupSpec] lists the duties). */
@Composable
public fun StapelChipGroup(
    chips: List<ChipSpec>,
    label: String,
    modifier: Modifier = Modifier,
    layout: ChipGroupLayout = ChipGroupLayout.Wrap,
    testTag: String? = null,
) {
    StapelTheme.skin.ChipGroup(ChipGroupSpec(chips, label, layout, testTag), modifier)
}

/** A divider through the skin. */
@Composable
public fun StapelDivider(modifier: Modifier = Modifier) {
    StapelTheme.skin.Divider(modifier)
}

/** How wide a page's content may grow. */
public enum class PaneMeasure(
    /** Maximum content width in dp; null = no limit. */
    public val maxWidthDp: Int?,
) {
    /** Forms, sign-in: 480. */
    Narrow(480),

    /** Reading: 720. */
    Reading(720),

    /** Dashboards: 1200. */
    Wide(1200),

    /** No limit. */
    Full(null),
}

/** Test tag of the content column of [StapelPage] (the node the gutter is applied to). */
public const val STAPEL_PAGE_CONTENT_TAG: String = "stapel.page.content"

/** Test tag of [StapelPage]'s top bar when the page draws it from `title`. */
public const val STAPEL_PAGE_TOP_BAR_TAG: String = "stapel.page.topbar"

/** Test tag of [StapelPage]'s action row when an outer chrome owns the title (no bar of its own). */
public const val STAPEL_PAGE_ACTIONS_TAG: String = "stapel.page.actions"

/** Test tag of the status-bar fade a floating chrome draws under its top bar (`SkinChrome.StatusBarScrim`). */
public const val STAPEL_STATUS_BAR_SCRIM_TAG: String = "stapel.chrome.status_scrim"

/** Scroll distance over which a large title collapses into the bar. */
public val LARGE_TITLE_COLLAPSE_DISTANCE: Dp = 96.dp

/**
 * The root of every screen, wiring once what every screen would otherwise wire itself:
 *
 * - the window [insets] (safe drawing: system bars, cutout **and the keyboard**, so a focused field
 *   is never under the IME) and THE page gutter (`StapelTheme.layout.pageGutter`) — a brick screen never
 *   writes a horizontal padding of its own;
 * - the top bar: a custom [topBar], or one drawn from [title] / [subtitle] / [avatar] / [navigation] /
 *   [actions]; with [largeTitle] it collapses from a large title into the bar as the content scrolls. A
 *   bar drawn from [title] is the content's chrome title ([StapelChromeTitle]): a [StapelScreenTitle]
 *   inside replaces [title] (and its subtitle and avatar) in the bar instead of drawing a second heading.
 *   Hosted under an outer chrome that names the screen ([LocalStapelChromeTitle], the app shell's bar),
 *   the page draws no bar of its own: [title], [subtitle] and [avatar] go to that chrome, [actions] stay
 *   as a row above the content, and [navigation] (back) is the outer chrome's;
 * - pull-to-refresh around the content when [refresh] is given;
 * - with [topBarBehavior] `HideOnScroll`, the bar lies over the content and the content pushes it off the
 *   screen ([CollapsingBarState]); a bar drawn from [title] fades its content on the way
 *   ([TopBarSpec.contentAlpha] from [CollapsingBarState.contentAlpha]; a custom [topBar] reads
 *   [LocalStapelCollapsingBar] itself). The page's own scroll joins it; with `scrollable = false` the content
 *   must scroll itself and join through [stapelCollapsingBar] and [stapelPageBarInset] (`LoadList` does).
 *   A large title, or a page hosted under an outer chrome, keeps the bar it has;
 * - the snackbar host over the content when [snackbars] is given (above the bottom bar and the keyboard).
 *
 * Under floating bottom chrome ([LocalStapelBottomChromeInset]) the page keeps that room clear: inside
 * its own scroll (the content passes under the chrome), or as plain padding when `scrollable = false`.
 * An [edgeToEdge] page that does not scroll leaves the room to its content (`LoadList` takes it).
 *
 * @param edgeToEdge content opts out of the gutter (media, lists that bleed).
 */
@Composable
public fun StapelPage(
    modifier: Modifier = Modifier,
    topBar: (@Composable () -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    measure: PaneMeasure = PaneMeasure.Reading,
    scrollable: Boolean = true,
    edgeToEdge: Boolean = false,
    title: String? = null,
    subtitle: String? = null,
    navigation: IconButtonSpec? = null,
    actions: List<IconButtonSpec> = emptyList(),
    largeTitle: Boolean = false,
    refresh: PullToRefreshSpec? = null,
    snackbars: StapelSnackbarHostState? = null,
    insets: WindowInsets = WindowInsets.safeDrawing,
    topBarBehavior: TopBarBehavior = TopBarBehavior.Pinned,
    avatar: AvatarSpec? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val gutter = if (edgeToEdge) 0.dp else StapelTheme.layout.pageGutter
    val density = LocalDensity.current
    val distance = with(density) { LARGE_TITLE_COLLAPSE_DISTANCE.toPx() }
    var collapsed by remember { mutableFloatStateOf(0f) }
    val collapsing = largeTitle && title != null && topBar == null
    val connection = remember(collapsing, distance) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!collapsing || available.y >= 0f) return Offset.Zero
                val before = collapsed
                collapsed = (collapsed - available.y).coerceAtMost(distance)
                return Offset(0f, -(collapsed - before))
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!collapsing || available.y <= 0f) return Offset.Zero
                val before = collapsed
                collapsed = (collapsed - available.y).coerceAtLeast(0f)
                return Offset(0f, before - collapsed)
            }
        }
    }
    // Under an outer chrome that already names the screen (the app shell's top bar), a page's `title` goes
    // to that chrome and the page draws no second title bar; its actions stay, as a row above the content.
    val outer = LocalStapelChromeTitle.current
    val nested = outer != null && topBar == null && title != null
    // A page that draws its bar from `title` names the screens inside it: their StapelScreenTitle goes to the bar.
    val ownTitle = if (!nested && topBar == null && title != null) remember { StapelChromeTitle() } else null
    val hiding = topBarBehavior == TopBarBehavior.HideOnScroll && !collapsing && !nested && (topBar != null || title != null)
    val hidingBar = if (hiding) rememberCollapsingBarState() else null
    // A skin whose top bars float lays the page's own bar over the content, which scrolls under it.
    val skinChrome = StapelTheme.skin.extension(SkinChromeKey)
    val floatingBar = skinChrome.floatingTopBar && !collapsing && !nested && (topBar != null || title != null)
    var floatingBarHeight by remember { mutableStateOf(0.dp) }
    val titleBar: @Composable () -> Unit = {
        if (title != null) {
            val inner = ownTitle?.spec
            StapelTheme.skin.TopBar(
                TopBarSpec(
                    inner?.text ?: title, navigation, actions, STAPEL_PAGE_TOP_BAR_TAG, if (inner != null) inner.subtitle else subtitle,
                    if (collapsing) (collapsed / distance).coerceIn(0f, 1f) else null,
                    avatar = if (inner != null) inner.avatar else avatar,
                    contentAlpha = hidingBar?.contentAlpha ?: 1f,
                ),
                Modifier,
            )
        }
    }
    // A floating bar keeps the top inset itself (the content scrolls under the status bar too).
    val boxInsets = if (floatingBar) insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom) else insets
    Box(modifier.fillMaxSize().background(StapelTheme.colors.surface).windowInsetsPadding(boxInsets)) {
        Column(Modifier.fillMaxSize()) {
            when {
                hiding || floatingBar -> Unit
                topBar != null -> topBar()
                nested -> {
                    StapelScreenTitle(title, subtitle = subtitle, avatar = avatar)
                    if (actions.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = gutter).stapelTag(STAPEL_PAGE_ACTIONS_TAG),
                            horizontalArrangement = Arrangement.End,
                        ) { actions.forEach { StapelTheme.skin.IconButton(it, Modifier) } }
                    }
                }
                else -> titleBar()
            }
            val body: @Composable () -> Unit = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    val scroll = rememberScrollState()
                    val chromeInset = LocalStapelBottomChromeInset.current
                    val topInset = LocalStapelTopChromeInset.current
                    Column(
                        modifier = Modifier
                            .then(measure.maxWidthDp?.let { Modifier.widthIn(max = it.dp) } ?: Modifier)
                            .fillMaxWidth()
                            .then(
                                if (scrollable) {
                                    Modifier
                                        .stapelCollapsingBar({ scroll.value <= scroll.viewportSize }, scroll::scrollBy)
                                        .verticalScroll(scroll)
                                        .padding(top = stapelPageBarInset() + topInset, bottom = chromeInset)
                                } else if (!edgeToEdge) {
                                    Modifier.padding(top = topInset, bottom = chromeInset)
                                } else {
                                    Modifier
                                },
                            )
                            .stapelTag(STAPEL_PAGE_CONTENT_TAG)
                            .padding(horizontal = gutter),
                        verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s4),
                    ) {
                        // The room is taken here unless the content is left to take it (edge to edge, scrolling itself).
                        val left = if (scrollable || !edgeToEdge) 0.dp else chromeInset
                        val topLeft = if (scrollable || !edgeToEdge) 0.dp else topInset
                        CompositionLocalProvider(LocalStapelBottomChromeInset provides left, LocalStapelTopChromeInset provides topLeft) {
                            if (ownTitle != null) {
                                CompositionLocalProvider(LocalStapelChromeTitle provides ownTitle) { content() }
                            } else {
                                content()
                            }
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().nestedScroll(connection).then(if (hiding) Modifier.clipToBounds() else Modifier)) {
                val bar: @Composable () -> Unit = { if (topBar != null) topBar() else titleBar() }
                val barInsets = if (floatingBar) Modifier.windowInsetsPadding(insets.only(WindowInsetsSides.Top)) else Modifier
                val statusBarHeight = if (floatingBar) insets.only(WindowInsetsSides.Top).asPaddingValues().calculateTopPadding() else 0.dp
                val layers: @Composable (Modifier) -> Unit = { contentArea ->
                    Box(Modifier.fillMaxSize().then(contentArea)) {
                        // The floating bar's room (a hiding bar reports its own through the collapsing state).
                        val covered = if (floatingBar && hidingBar == null) floatingBarHeight else 0.dp
                        CompositionLocalProvider(
                            LocalStapelCollapsingBar provides hidingBar,
                            LocalStapelTopChromeInset provides LocalStapelTopChromeInset.current + covered,
                        ) {
                            if (refresh != null) StapelTheme.skin.PullToRefresh(refresh, Modifier.fillMaxSize(), body) else body()
                        }
                    }
                    if (hidingBar != null) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .onSizeChanged { hidingBar.heightPx = it.height.toFloat() }
                                .graphicsLayer { translationY = -hidingBar.offsetPx }
                                .then(barInsets),
                        ) { bar() }
                    } else if (floatingBar) {
                        skinChrome.StatusBarScrim(statusBarHeight, Modifier.stapelTag(STAPEL_STATUS_BAR_SCRIM_TAG))
                        Box(Modifier.fillMaxWidth().onSizeChanged { floatingBarHeight = with(density) { it.height.toDp() } }.then(barInsets)) { bar() }
                    }
                }
                // Keyed on the skin, not on this page's state: the content keeps its place (and its state)
                // when the bar starts or stops floating.
                if (skinChrome.floatingTopBar) skinChrome.Host(layers) else layers(Modifier)
                if (snackbars != null) {
                    StapelSnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter).padding(horizontal = gutter))
                }
            }
            bottomBar?.invoke()
        }
    }
}
