package stapel.ui.skin

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import stapel.runtime.Analytics
import stapel.runtime.InteractionKind
import stapel.runtime.InteractionKind.Click
import stapel.runtime.InteractionKind.Refresh
import stapel.runtime.InteractionKind.Select
import stapel.runtime.InteractionKind.Toggle
import stapel.runtime.StapelEvent
import stapel.runtime.TrackedEvent
import stapel.runtime.Tracking
import stapel.runtime.track
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelTestTags

/**
 * The one place a spec's `event` is recorded and its test tag derived: the theme hands every slot call
 * through this skin, which wraps each handler of a spec carrying an `event` so one call records it
 * (`LocalStapelAnalytics`, with the interaction's `kind`) and then runs the handler, fills the spec's
 * `testTag` from the event's identity when the caller gave none, and passes the armed spec (its `event`
 * cleared) to the project's skin. Nested specs (dialog actions, a banner's action, top-bar buttons, a
 * field's trailing action, menu items, chips of a group, the navigation's action, a row's avatar) are
 * armed with their container, so a skin drawing them through its own slots records them once. A text
 * field records one `edit` when focus leaves it changed. Skins never see a recording event; whether a tag
 * is written at all is the skin's `optionalTestTag` (`LocalStapelTestTags`).
 *
 * Cost with test tags off (measured in `TagCostTest`): a spec whose event records nothing (a mark, an
 * opt-out, a flow step, no event) is handed to the skin unchanged — no allocation; a spec whose event
 * records is copied once per recomposition to carry its wrapped handler.
 */
internal class TrackingSkin private constructor(val delegate: StapelSkin) : StapelSkin {
    @Composable
    override fun Button(spec: ButtonSpec, modifier: Modifier) = delegate.Button(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun IconButton(spec: IconButtonSpec, modifier: Modifier) = delegate.IconButton(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun TextField(spec: TextFieldSpec, modifier: Modifier) {
        val analytics = LocalStapelAnalytics.current
        delegate.TextField(spec.armed(analytics, LocalStapelTestTags.current), modifier.recordEdit(spec.state, spec.event, analytics))
    }

    @Composable
    override fun CodeField(spec: CodeFieldSpec, modifier: Modifier) = delegate.CodeField(spec, modifier)

    @Composable
    override fun Dialog(spec: DialogSpec, content: @Composable () -> Unit) = delegate.Dialog(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), content)

    @Composable
    override fun Banner(spec: BannerSpec, modifier: Modifier) = delegate.Banner(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun Progress(spec: ProgressSpec, modifier: Modifier) = delegate.Progress(spec, modifier)

    @Composable
    override fun Surface(spec: SurfaceSpec, modifier: Modifier, content: @Composable () -> Unit) =
        delegate.Surface(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier, content)

    @Composable
    override fun ListItem(spec: ListItemSpec, modifier: Modifier) = delegate.ListItem(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun TopBar(spec: TopBarSpec, modifier: Modifier) = delegate.TopBar(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun Divider(modifier: Modifier) = delegate.Divider(modifier)

    @Composable
    override fun Snackbar(spec: SnackbarSpec, modifier: Modifier) = delegate.Snackbar(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun Toggle(spec: ToggleSpec, modifier: Modifier) = delegate.Toggle(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun Tabs(spec: TabsSpec, modifier: Modifier) = delegate.Tabs(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun Chip(spec: ChipSpec, modifier: Modifier) = delegate.Chip(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun Avatar(spec: AvatarSpec, modifier: Modifier) = delegate.Avatar(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun Badge(spec: BadgeSpec, modifier: Modifier, content: @Composable () -> Unit) = delegate.Badge(spec, modifier, content)

    @Composable
    override fun NavigationBar(spec: NavigationSpec, modifier: Modifier) =
        delegate.NavigationBar(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun NavigationRail(spec: NavigationSpec, modifier: Modifier) =
        delegate.NavigationRail(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun PullToRefresh(spec: PullToRefreshSpec, modifier: Modifier, content: @Composable () -> Unit) =
        delegate.PullToRefresh(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier, content)

    @Composable
    override fun Select(spec: SelectSpec, modifier: Modifier) = delegate.Select(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun PagerIndicator(spec: PagerIndicatorSpec, modifier: Modifier) =
        delegate.PagerIndicator(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun Menu(spec: MenuSpec, modifier: Modifier, anchor: @Composable () -> Unit) =
        delegate.Menu(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier, anchor)

    @Composable
    override fun Stepper(spec: StepperSpec, modifier: Modifier) = delegate.Stepper(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun ChipGroup(spec: ChipGroupSpec, modifier: Modifier) = delegate.ChipGroup(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    @Composable
    override fun ListStatus(spec: ListStatusSpec, modifier: Modifier) = delegate.ListStatus(spec.armed(LocalStapelAnalytics.current, LocalStapelTestTags.current), modifier)

    override fun <T : Any> extension(key: SkinExtensionKey<T>): T = delegate.extension(key)

    override fun equals(other: Any?): Boolean = other is TrackingSkin && other.delegate == delegate

    override fun hashCode(): Int = delegate.hashCode()

    override fun toString(): String = "TrackingSkin($delegate)"

    companion object {
        /** [skin] with its spec events recorded (once: an already wrapped skin is returned as it is). */
        fun of(skin: StapelSkin): StapelSkin = if (skin is TrackingSkin) skin else TrackingSkin(skin)
    }
}

/** True when this outcome puts something on the wire (a declared event); a mark, a flow step and an opt-out record nothing. */
internal val Tracking.records: Boolean get() = this is StapelEvent || this is TrackedEvent

/**
 * The tag a spec carries: the caller's explicit one, else (only while test tags are on) its event's
 * identity. With tags off nothing is derived, so a spec whose event records nothing is passed through as
 * it is (no copy).
 */
private fun tagOf(explicit: String?, event: Tracking, tags: Boolean): String? = if (tags) explicit ?: event.id else explicit

private fun Tracking.arm(analytics: Analytics, kind: InteractionKind, handler: () -> Unit): () -> Unit = {
    analytics.track(this, kind = kind)
    handler()
}

private fun <T> Tracking.arm(analytics: Analytics, kind: InteractionKind, prop: String, handler: (T) -> Unit): (T) -> Unit = { value ->
    analytics.track(this, mapOf(prop to value.toString()), kind)
    handler(value)
}

/**
 * Records one `edit` of [event] when focus leaves the field and its text differs from what it held when
 * focus arrived. The text itself never leaves: only `kind`.
 */
@Composable
private fun Modifier.recordEdit(state: TextFieldState, event: Tracking, analytics: Analytics): Modifier {
    if (!event.records) return this
    val latest by rememberUpdatedState(event)
    val focused = remember(state) { FocusSnapshot() }
    return onFocusChanged { focus ->
        if (focus.hasFocus && focused.text == null) {
            focused.text = state.text.toString()
        } else if (!focus.hasFocus) {
            val before = focused.text ?: return@onFocusChanged
            focused.text = null
            if (state.text.toString() != before) analytics.track(latest, kind = InteractionKind.Edit)
        }
    }
}

/** The text a field held when focus arrived (null while unfocused). */
private class FocusSnapshot {
    var text: String? = null
}

internal fun ButtonSpec.armed(a: Analytics, tags: Boolean): ButtonSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return ButtonSpec(label, e?.arm(a, Click, onClick) ?: onClick, variant, size, enabled, loading, gatedReason, leadingIcon, fillWidth, tag, if (e != null) SkinDrawn else event)
}

internal fun IconButtonSpec.armed(a: Analytics, tags: Boolean): IconButtonSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return IconButtonSpec(icon, contentDescription, e?.arm(a, Click, onClick) ?: onClick, enabled, tone, tag, if (e != null) SkinDrawn else event)
}

internal fun TextFieldSpec.armed(a: Analytics, tags: Boolean): TextFieldSpec {
    val tag = tagOf(testTag, event, tags)
    val armedAction = trailingAction?.armed(a, tags)
    if (armedAction === trailingAction && tag == testTag && !event.records) return this
    return TextFieldSpec(
        state, label, kind, placeholder, supportingText, error, enabled, readOnly, leadingIcon, suffix, armedAction, imeAction,
        onImeAction, autofill, minLines, maxLines, tag, loading, clearLabel, inputTransformation, outputTransformation,
        if (event.records) SkinDrawn else event,
    )
}

internal fun DialogSpec.armed(a: Analytics, tags: Boolean): DialogSpec {
    val armedActions = actions.map { it.armed(a, tags) }
    if (armedActions.indices.all { armedActions[it] === actions[it] }) return this
    return DialogSpec(
        onDismiss, surface, title, accessibleName, dismissLabel, dismissible, footer, testTag, icon, headerAlignment, armedActions, actionsLayout,
    )
}

internal fun BannerSpec.armed(a: Analytics, tags: Boolean): BannerSpec {
    val armedAction = action?.armed(a, tags)
    if (armedAction === action) return this
    return BannerSpec(tone, message, title, detail, armedAction, onDismiss, dismissLabel, testTag)
}

internal fun SurfaceSpec.armed(a: Analytics, tags: Boolean): SurfaceSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return SurfaceSpec(tone, elevation, bordered, onClick?.let { h -> e?.arm(a, Click, h) ?: h }, tag, if (e != null) SkinDrawn else event)
}

internal fun ListItemSpec.armed(a: Analytics, tags: Boolean): ListItemSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    val armedMedia = (media as? ListItemMedia.Avatar)?.let { m -> m.spec.armed(a, tags).let { if (it === m.spec) m else ListItemMedia.Avatar(it) } } ?: media
    if (e == null && armedMedia === media && tag == testTag) return this
    val armedAccessory = (accessory as? ListItemAccessory.Toggle)?.takeIf { e != null }
        ?.let { ListItemAccessory.Toggle(it.kind, it.checked, e!!.arm(a, Toggle, "checked", it.onCheckedChange)) } ?: accessory
    return ListItemSpec(
        headline, supporting, overline, leading, trailing, onClick?.let { h -> e?.arm(a, Click, h) ?: h }, selected, enabled, tag,
        armedMedia, value, armedAccessory, headlineMaxLines, supportingMaxLines, if (e != null) SkinDrawn else event,
    )
}

internal fun TopBarSpec.armed(a: Analytics, tags: Boolean): TopBarSpec {
    val nav = navigation?.armed(a, tags)
    val armedActions = actions.map { it.armed(a, tags) }
    val armedAvatar = avatar?.armed(a, tags)
    if (nav === navigation && armedAvatar === avatar && armedActions.indices.all { armedActions[it] === actions[it] }) return this
    return TopBarSpec(title, nav, armedActions, testTag, subtitle, collapsedFraction, armedAvatar, contentAlpha)
}

internal fun SnackbarSpec.armed(a: Analytics, tags: Boolean): SnackbarSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return SnackbarSpec(message, tone, actionLabel, onAction?.let { h -> e?.arm(a, Click, h) ?: h }, onDismiss, tag, if (e != null) SkinDrawn else event)
}

internal fun ToggleSpec.armed(a: Analytics, tags: Boolean): ToggleSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return ToggleSpec(
        kind, checked, e?.arm(a, Toggle, "checked", onCheckedChange) ?: onCheckedChange, label, enabled, tag, supporting, indeterminate, error,
        controlAtEnd, if (e != null) SkinDrawn else event,
    )
}

internal fun TabsSpec.armed(a: Analytics, tags: Boolean): TabsSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return TabsSpec(items, selectedIndex, e?.arm(a, Select, "index", onSelect) ?: onSelect, variant, tag, icons, iconOnly, scrollable, if (e != null) SkinDrawn else event)
}

internal fun ChipSpec.armed(a: Analytics, tags: Boolean): ChipSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return ChipSpec(
        label, kind, selected, onClick?.let { h -> e?.arm(a, if (kind == ChipKind.Filter) Toggle else Select, h) ?: h }, tone, tag, leadingIcon,
        onRemove, removeLabel, enabled, size, if (e != null) SkinDrawn else event,
    )
}

internal fun AvatarSpec.armed(a: Analytics, tags: Boolean): AvatarSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return AvatarSpec(
        initials, contentDescription, size, icon, image, badge, badgePlacement, onClick?.let { h -> e?.arm(a, Click, h) ?: h }, tag,
        if (e != null) SkinDrawn else event,
    )
}

internal fun SelectSpec.armed(a: Analytics, tags: Boolean): SelectSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return SelectSpec(label, value, e?.arm(a, Click, onClick) ?: onClick, placeholder, supportingText, error, enabled, leadingIcon, tag, if (e != null) SkinDrawn else event)
}

internal fun PagerIndicatorSpec.armed(a: Analytics, tags: Boolean): PagerIndicatorSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return PagerIndicatorSpec(
        count, current, description, onSelect?.let { h -> e?.arm(a, Select, "index", h) ?: h }, dotLabel, maxDots, tag, if (e != null) SkinDrawn else event,
    )
}

internal fun MenuItemSpec.armed(a: Analytics, tags: Boolean): MenuItemSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return MenuItemSpec(label, e?.arm(a, Click, onClick) ?: onClick, icon, enabled, destructive, tag, if (e != null) SkinDrawn else event)
}

internal fun MenuSpec.armed(a: Analytics, tags: Boolean): MenuSpec {
    val armedItems = items.map { it.armed(a, tags) }
    if (armedItems.indices.all { armedItems[it] === items[it] }) return this
    return MenuSpec(expanded, onDismiss, armedItems, label, testTag)
}

internal fun StepperSpec.armed(a: Analytics, tags: Boolean): StepperSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return StepperSpec(
        value, e?.arm(a, Select, "value", onValueChange) ?: onValueChange, label, decrementLabel, incrementLabel, min, max, step, valueText, enabled, tag,
        if (e != null) SkinDrawn else event,
    )
}

internal fun ChipGroupSpec.armed(a: Analytics, tags: Boolean): ChipGroupSpec {
    val armedChips = chips.map { it.armed(a, tags) }
    if (armedChips.indices.all { armedChips[it] === chips[it] }) return this
    return ChipGroupSpec(armedChips, label, layout, testTag)
}

internal fun NavigationSpec.armed(a: Analytics, tags: Boolean): NavigationSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    val armedAction = action?.armed(a, tags)
    if (e == null && armedAction === action && tag == testTag) return this
    return NavigationSpec(items, selectedId, e?.arm(a, Select, "destination", onSelect) ?: onSelect, tag, armedAction, if (e != null) SkinDrawn else event)
}

internal fun PullToRefreshSpec.armed(a: Analytics, tags: Boolean): PullToRefreshSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return PullToRefreshSpec(refreshing, e?.arm(a, Refresh, onRefresh) ?: onRefresh, label, tag, if (e != null) SkinDrawn else event)
}

internal fun ListStatusSpec.armed(a: Analytics, tags: Boolean): ListStatusSpec {
    val tag = tagOf(testTag, event, tags)
    val e = event.takeIf { it.records }
    if (e == null && tag == testTag) return this
    return ListStatusSpec(kind, message, actionLabel, onAction?.let { h -> e?.arm(a, Click, h) ?: h }, tag, if (e != null) SkinDrawn else event)
}
