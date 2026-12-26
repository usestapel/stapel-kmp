package stapel.ui.skin

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import stapel.runtime.Analytics
import stapel.runtime.StapelEvent
import stapel.runtime.TrackedEvent
import stapel.runtime.Tracking
import stapel.runtime.track
import stapel.ui.LocalStapelAnalytics

/**
 * The one place a spec's `event` is recorded: the theme hands every slot call through this skin, which
 * wraps each handler of a spec carrying an `event` so one call records it (`LocalStapelAnalytics`) and
 * then runs the handler, and passes the armed spec (its `event` cleared) to the project's skin. Nested
 * specs (dialog actions, a banner's action, top-bar buttons, a field's trailing action, menu items,
 * chips of a group, the navigation's action, a row's avatar) are armed with their container, so a skin
 * drawing them through its own slots records them once. Skins never see an event.
 */
internal class TrackingSkin private constructor(val delegate: StapelSkin) : StapelSkin {
    @Composable
    override fun Button(spec: ButtonSpec, modifier: Modifier) = delegate.Button(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun IconButton(spec: IconButtonSpec, modifier: Modifier) = delegate.IconButton(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun TextField(spec: TextFieldSpec, modifier: Modifier) = delegate.TextField(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun CodeField(spec: CodeFieldSpec, modifier: Modifier) = delegate.CodeField(spec, modifier)

    @Composable
    override fun Dialog(spec: DialogSpec, content: @Composable () -> Unit) = delegate.Dialog(spec.armed(LocalStapelAnalytics.current), content)

    @Composable
    override fun Banner(spec: BannerSpec, modifier: Modifier) = delegate.Banner(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun Progress(spec: ProgressSpec, modifier: Modifier) = delegate.Progress(spec, modifier)

    @Composable
    override fun Surface(spec: SurfaceSpec, modifier: Modifier, content: @Composable () -> Unit) =
        delegate.Surface(spec.armed(LocalStapelAnalytics.current), modifier, content)

    @Composable
    override fun ListItem(spec: ListItemSpec, modifier: Modifier) = delegate.ListItem(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun TopBar(spec: TopBarSpec, modifier: Modifier) = delegate.TopBar(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun Divider(modifier: Modifier) = delegate.Divider(modifier)

    @Composable
    override fun Snackbar(spec: SnackbarSpec, modifier: Modifier) = delegate.Snackbar(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun Toggle(spec: ToggleSpec, modifier: Modifier) = delegate.Toggle(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun Tabs(spec: TabsSpec, modifier: Modifier) = delegate.Tabs(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun Chip(spec: ChipSpec, modifier: Modifier) = delegate.Chip(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun Avatar(spec: AvatarSpec, modifier: Modifier) = delegate.Avatar(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun Badge(spec: BadgeSpec, modifier: Modifier, content: @Composable () -> Unit) = delegate.Badge(spec, modifier, content)

    @Composable
    override fun NavigationBar(spec: NavigationSpec, modifier: Modifier) =
        delegate.NavigationBar(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun NavigationRail(spec: NavigationSpec, modifier: Modifier) =
        delegate.NavigationRail(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun PullToRefresh(spec: PullToRefreshSpec, modifier: Modifier, content: @Composable () -> Unit) =
        delegate.PullToRefresh(spec.armed(LocalStapelAnalytics.current), modifier, content)

    @Composable
    override fun Select(spec: SelectSpec, modifier: Modifier) = delegate.Select(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun PagerIndicator(spec: PagerIndicatorSpec, modifier: Modifier) =
        delegate.PagerIndicator(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun Menu(spec: MenuSpec, modifier: Modifier, anchor: @Composable () -> Unit) =
        delegate.Menu(spec.armed(LocalStapelAnalytics.current), modifier, anchor)

    @Composable
    override fun Stepper(spec: StepperSpec, modifier: Modifier) = delegate.Stepper(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun ChipGroup(spec: ChipGroupSpec, modifier: Modifier) = delegate.ChipGroup(spec.armed(LocalStapelAnalytics.current), modifier)

    @Composable
    override fun ListStatus(spec: ListStatusSpec, modifier: Modifier) = delegate.ListStatus(spec.armed(LocalStapelAnalytics.current), modifier)

    override fun <T : Any> extension(key: SkinExtensionKey<T>): T = delegate.extension(key)

    override fun equals(other: Any?): Boolean = other is TrackingSkin && other.delegate == delegate

    override fun hashCode(): Int = delegate.hashCode()

    override fun toString(): String = "TrackingSkin($delegate)"

    companion object {
        /** [skin] with its spec events recorded (once: an already wrapped skin is returned as it is). */
        fun of(skin: StapelSkin): StapelSkin = if (skin is TrackingSkin) skin else TrackingSkin(skin)
    }
}

/** True when this outcome puts something on the wire (a declared event); a flow step and an opt-out record nothing. */
private val Tracking.records: Boolean get() = this is StapelEvent || this is TrackedEvent

private fun Tracking.arm(analytics: Analytics, handler: () -> Unit): () -> Unit = {
    analytics.track(this)
    handler()
}

private fun <T> Tracking.arm(analytics: Analytics, prop: String, handler: (T) -> Unit): (T) -> Unit = { value ->
    analytics.track(this, mapOf(prop to value.toString()))
    handler(value)
}

internal fun ButtonSpec.armed(a: Analytics): ButtonSpec {
    val e = event.takeIf { it.records } ?: return this
    return ButtonSpec(label, e.arm(a, onClick), variant, size, enabled, loading, gatedReason, leadingIcon, fillWidth, testTag, SkinDrawn)
}

internal fun IconButtonSpec.armed(a: Analytics): IconButtonSpec {
    val e = event.takeIf { it.records } ?: return this
    return IconButtonSpec(icon, contentDescription, e.arm(a, onClick), enabled, tone, testTag, SkinDrawn)
}

internal fun TextFieldSpec.armed(a: Analytics): TextFieldSpec {
    val action = trailingAction ?: return this
    val armedAction = action.armed(a)
    if (armedAction === action) return this
    return TextFieldSpec(
        state, label, kind, placeholder, supportingText, error, enabled, readOnly, leadingIcon, suffix, armedAction, imeAction,
        onImeAction, autofill, minLines, maxLines, testTag, loading, clearLabel, inputTransformation, outputTransformation,
    )
}

internal fun DialogSpec.armed(a: Analytics): DialogSpec {
    val armedActions = actions.map { it.armed(a) }
    if (armedActions.indices.all { armedActions[it] === actions[it] }) return this
    return DialogSpec(
        onDismiss, surface, title, accessibleName, dismissLabel, dismissible, footer, testTag, icon, headerAlignment, armedActions, actionsLayout, scrollContent,
    )
}

internal fun BannerSpec.armed(a: Analytics): BannerSpec {
    val armedAction = action?.armed(a)
    if (armedAction === action) return this
    return BannerSpec(tone, message, title, detail, armedAction, onDismiss, dismissLabel, testTag)
}

internal fun SurfaceSpec.armed(a: Analytics): SurfaceSpec {
    val e = event.takeIf { it.records } ?: return this
    return SurfaceSpec(tone, elevation, bordered, onClick?.let { e.arm(a, it) }, testTag, SkinDrawn)
}

internal fun ListItemSpec.armed(a: Analytics): ListItemSpec {
    val e = event.takeIf { it.records }
    val armedMedia = (media as? ListItemMedia.Avatar)?.let { m -> m.spec.armed(a).let { if (it === m.spec) m else ListItemMedia.Avatar(it) } } ?: media
    if (e == null && armedMedia === media) return this
    val armedAccessory = (accessory as? ListItemAccessory.Toggle)?.takeIf { e != null }
        ?.let { ListItemAccessory.Toggle(it.kind, it.checked, e!!.arm(a, "checked", it.onCheckedChange)) } ?: accessory
    return ListItemSpec(
        headline, supporting, overline, leading, trailing, onClick?.let { if (e != null) e.arm(a, it) else it }, selected, enabled, testTag,
        armedMedia, value, armedAccessory, headlineMaxLines, supportingMaxLines, SkinDrawn,
    )
}

internal fun TopBarSpec.armed(a: Analytics): TopBarSpec {
    val nav = navigation?.armed(a)
    val armedActions = actions.map { it.armed(a) }
    val armedAvatar = avatar?.armed(a)
    if (nav === navigation && armedAvatar === avatar && armedActions.indices.all { armedActions[it] === actions[it] }) return this
    return TopBarSpec(title, nav, armedActions, testTag, subtitle, collapsedFraction, armedAvatar, contentAlpha)
}

internal fun SnackbarSpec.armed(a: Analytics): SnackbarSpec {
    val e = event.takeIf { it.records } ?: return this
    return SnackbarSpec(message, tone, actionLabel, onAction?.let { e.arm(a, it) }, onDismiss, testTag, SkinDrawn)
}

internal fun ToggleSpec.armed(a: Analytics): ToggleSpec {
    val e = event.takeIf { it.records } ?: return this
    return ToggleSpec(kind, checked, e.arm(a, "checked", onCheckedChange), label, enabled, testTag, supporting, indeterminate, error, controlAtEnd, SkinDrawn)
}

internal fun TabsSpec.armed(a: Analytics): TabsSpec {
    val e = event.takeIf { it.records } ?: return this
    return TabsSpec(items, selectedIndex, e.arm(a, "index", onSelect), variant, testTag, icons, iconOnly, scrollable, SkinDrawn)
}

internal fun ChipSpec.armed(a: Analytics): ChipSpec {
    val e = event.takeIf { it.records } ?: return this
    return ChipSpec(label, kind, selected, onClick?.let { e.arm(a, it) }, tone, testTag, leadingIcon, onRemove, removeLabel, enabled, size, SkinDrawn)
}

internal fun AvatarSpec.armed(a: Analytics): AvatarSpec {
    val e = event.takeIf { it.records } ?: return this
    return AvatarSpec(initials, contentDescription, size, icon, image, badge, badgePlacement, onClick?.let { e.arm(a, it) }, testTag, SkinDrawn)
}

internal fun SelectSpec.armed(a: Analytics): SelectSpec {
    val e = event.takeIf { it.records } ?: return this
    return SelectSpec(label, value, e.arm(a, onClick), placeholder, supportingText, error, enabled, leadingIcon, testTag, SkinDrawn)
}

internal fun PagerIndicatorSpec.armed(a: Analytics): PagerIndicatorSpec {
    val e = event.takeIf { it.records } ?: return this
    return PagerIndicatorSpec(count, current, description, onSelect?.let { e.arm(a, "index", it) }, dotLabel, maxDots, testTag, SkinDrawn)
}

internal fun MenuItemSpec.armed(a: Analytics): MenuItemSpec {
    val e = event.takeIf { it.records } ?: return this
    return MenuItemSpec(label, e.arm(a, onClick), icon, enabled, destructive, testTag, SkinDrawn)
}

internal fun MenuSpec.armed(a: Analytics): MenuSpec {
    val armedItems = items.map { it.armed(a) }
    if (armedItems.indices.all { armedItems[it] === items[it] }) return this
    return MenuSpec(expanded, onDismiss, armedItems, label, testTag)
}

internal fun StepperSpec.armed(a: Analytics): StepperSpec {
    val e = event.takeIf { it.records } ?: return this
    return StepperSpec(value, e.arm(a, "value", onValueChange), label, decrementLabel, incrementLabel, min, max, step, valueText, enabled, testTag, SkinDrawn)
}

internal fun ChipGroupSpec.armed(a: Analytics): ChipGroupSpec {
    val armedChips = chips.map { it.armed(a) }
    if (armedChips.indices.all { armedChips[it] === chips[it] }) return this
    return ChipGroupSpec(armedChips, label, layout, testTag)
}

internal fun NavigationSpec.armed(a: Analytics): NavigationSpec {
    val e = event.takeIf { it.records }
    val armedAction = action?.armed(a)
    if (e == null && armedAction === action) return this
    return NavigationSpec(items, selectedId, if (e != null) e.arm(a, "destination", onSelect) else onSelect, testTag, armedAction, SkinDrawn)
}

internal fun PullToRefreshSpec.armed(a: Analytics): PullToRefreshSpec {
    val e = event.takeIf { it.records } ?: return this
    return PullToRefreshSpec(refreshing, e.arm(a, onRefresh), label, testTag, SkinDrawn)
}

internal fun ListStatusSpec.armed(a: Analytics): ListStatusSpec {
    val e = event.takeIf { it.records } ?: return this
    return ListStatusSpec(kind, message, actionLabel, onAction?.let { e.arm(a, it) }, testTag, SkinDrawn)
}
