package stapel.search.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiStrings
import stapel.runtime.Untracked
import stapel.search.facet.FilterItem
import stapel.search.facet.steps
import stapel.search.model.HitCount
import stapel.search.model.SearchRange
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.ui.internal.groupedNumber
import stapel.search.ui.internal.plainNumber
import stapel.search.ui.internal.unitOf
import stapel.search.ui.internal.words
import stapel.ui.EmptyState
import stapel.ui.ErrorState
import stapel.ui.SectionHeader
import stapel.ui.SectionHeaderSize
import stapel.ui.StapelButton
import stapel.ui.StapelDialog
import stapel.ui.StapelListItem
import stapel.ui.StapelProgress
import stapel.ui.StapelText
import stapel.ui.StapelTextField
import stapel.ui.StapelIcon
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelTheme
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ListItemAccessory
import stapel.ui.skin.ListItemValue
import stapel.ui.skin.TextFieldKind
import stapel.ui.skin.ToggleKind
import stapel.ui.stapelPlural
import stapel.ui.stapelString

/** Beyond this the filters scroll, so the buttons under them stay in sight. */
private val PanelMaxHeight = 480.dp

/** Values shown before a long list is folded. */
private const val FOLDED = 6

private val DraftOnly = Untracked("a draft change; applying records")

/**
 * The filters over a draft: a sheet on a phone, a dialog elsewhere. Closing it leaves the search as it was.
 *
 * @param only the one filter to show, or [SECTION]; null for all of them, and while the search has no such filter.
 * @param sections whether the category is one of the filters; a page that belongs to a category keeps it.
 */
@Composable
internal fun FiltersSheet(draft: FilterDraftState, onDraft: (FilterDraftIntent) -> Unit, only: String? = null, sections: Boolean = false) {
    val alone = only?.let { slug -> draft.items.firstOrNull { it.slug == slug } }
    val picked = draft.draft.filterCount
    StapelDialog(
        onDismiss = { onDraft(FilterDraftIntent.Cancel) },
        dismissLabel = stapelString(SearchStrings.FiltersClose),
        title = if (only == SECTION) stapelString(SearchStrings.Section) else alone?.let { words(it.label) } ?: stapelString(SearchStrings.Filters),
        testTag = SearchTestTags.SHEET,
        footer = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (picked > 0 && alone == null && only != SECTION) {
                    StapelButton(
                        stapelString(SearchStrings.Clear), { onDraft(FilterDraftIntent.Clear) },
                        variant = ButtonVariant.Text,
                        testTag = SearchTestTags.CLEAR_DRAFT,
                        event = SearchUiEvents.FiltersCleared.with("from" to "sheet"),
                    )
                }
                StapelButton(
                    applyLabel(draft), { onDraft(FilterDraftIntent.Confirm) },
                    Modifier.weight(1f),
                    fillWidth = true,
                    variant = if (!draft.counting && draft.count == HitCount.Exact(0)) ButtonVariant.Secondary else ButtonVariant.Primary,
                    testTag = SearchTestTags.APPLY,
                    event = SearchUiEvents.FiltersApplied.with("count" to picked.toString()),
                )
            }
        },
    ) {
        FilterPanel(draft, onDraft, only = alone?.slug ?: only.takeIf { it == SECTION }, sections = sections, modifier = Modifier.heightIn(max = PanelMaxHeight).verticalScroll(rememberScrollState()))
    }
}

/** The number belongs to the draft on screen, so while it is read again the button names none. */
@Composable
private fun applyLabel(draft: FilterDraftState): String = when (val count = draft.count.takeUnless { draft.counting }) {
    HitCount.Exact(0) -> stapelString(SearchStrings.ShowNone)
    is HitCount.Exact -> stapelPlural(SearchStrings.ShowExact, count.value.toLong())
    is HitCount.AtLeast -> stapelPlural(SearchStrings.ShowAtLeast, count.value.toLong())
    else -> stapelString(SearchStrings.Show)
}

/** The controls of a filter draft, for a host that shows them in a place of its own. It does not scroll itself. */
@Composable
public fun FilterPanel(draft: FilterDraftState, onDraft: (FilterDraftIntent) -> Unit, modifier: Modifier = Modifier) {
    FilterPanel(draft, onDraft, only = null, sections = false, modifier = modifier)
}

/** [FilterPanel] of the one filter [only] of [items], or of all of them; one alone is named by what is around it. */
@Composable
internal fun FilterPanel(
    draft: FilterDraftState,
    onDraft: (FilterDraftIntent) -> Unit,
    only: String?,
    sections: Boolean,
    modifier: Modifier,
    items: List<FilterItem> = draft.items,
) {
    if (draft.describing) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { StapelProgress(label = stapelString(CoreUiStrings.Loading)) }
        return
    }
    val shown = items.filter { only == null || it.slug == only }
    val error = draft.error
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s4)) {
        if (error != null) {
            ErrorState(
                error,
                Modifier.fillMaxWidth(),
                retry = TrackedAction({ onDraft(FilterDraftIntent.Retry) }, SearchUiEvents.LoadRetried.with("part" to "filters")),
                testTag = SearchTestTags.FILTERS_ERROR,
            )
        } else if (shown.isEmpty() && only != SECTION) {
            EmptyState(stapelString(SearchStrings.NoFilters))
        }
        if (sections && (only == null || only == SECTION)) Sections(draft, onDraft, named = only == null)
        for (item in shown) {
            key(item is FilterItem.Between, item.slug) {
                when (item) {
                    is FilterItem.Choice -> Choice(item, onDraft)
                    is FilterItem.Between -> Between(item, draft.edition, onDraft)
                }
            }
        }
        if (draft.facets.approximate) {
            StapelText(stapelString(SearchStrings.Approximate), style = StapelTheme.type.caption, color = StapelTheme.colors.textMuted)
        }
    }
}

/** The one filter of a sheet that is no feature: the category. */
internal const val SECTION: String = "stapel.search.section"

/** The way to the category searched in, every step of it a way back, and the categories with results under it. */
@Composable
private fun Sections(draft: FilterDraftState, onDraft: (FilterDraftIntent) -> Unit, named: Boolean) {
    val names = LocalSearchCategoryNames.current
    val steps = draft.facets.steps(draft.draft)
    // Without names there would be ids to choose from.
    if (names === SearchCategoryNames.None || steps.isEmpty) return
    var unfolded by remember(steps.path) { mutableStateOf(false) }
    @Composable
    fun Step(category: String?, text: String, icon: StapelIcon?, count: Int? = null) {
        val here = category == steps.path.lastOrNull()
        StapelListItem(
            text,
            leading = icon?.let { { StapelIconView(it, null, size = 20.dp, tint = StapelTheme.colors.textMuted) } },
            onClick = if (here) null else ({ onDraft(FilterDraftIntent.Enter(category)) }),
            selected = here,
            value = count?.let { ListItemValue(it.toString()) },
            testTag = SearchTestTags.section(category),
            event = DraftOnly,
        )
    }
    Column(Modifier.fillMaxWidth()) {
        if (named) SectionHeader(stapelString(SearchStrings.Section), size = SectionHeaderSize.Small)
        if (steps.path.isNotEmpty()) Step(null, stapelString(SearchStrings.AllSections), StapelIconIds.ArrowBack)
        for (category in steps.path) key(category) {
            Step(category, names.name(category) ?: NOT_YET, StapelIconIds.ArrowBack.takeIf { category != steps.path.last() })
        }
        for (section in if (unfolded) steps.below else steps.below.take(FOLDED)) key(section.category) {
            Step(section.category, names.name(section.category) ?: NOT_YET, null, section.count)
        }
        if (steps.below.size > FOLDED) {
            StapelButton(
                if (unfolded) stapelString(SearchStrings.ShowLess) else stapelString(SearchStrings.ShowAll, "count" to steps.below.size),
                { unfolded = !unfolded },
                variant = ButtonVariant.Text,
                testTag = SearchTestTags.fold(SECTION),
                event = Untracked("folds a list of values"),
            )
        }
    }
}

/** A name that is being read keeps its line. */
internal const val NOT_YET: String = "\u00A0"

@Composable
private fun Choice(item: FilterItem.Choice, onDraft: (FilterDraftIntent) -> Unit) {
    var unfolded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        val waitsFor = item.waitsFor
        SectionHeader(
            words(item.label),
            size = SectionHeaderSize.Small,
            description = waitsFor?.let { stapelString(SearchStrings.ParentFirst, "parent" to words(it)) },
        )
        // A picked value is never folded away: it could not be taken off.
        val shown = if (unfolded) item.options else item.options.filterIndexed { index, option -> index < FOLDED || option.selected }
        for (option in shown) {
            StapelListItem(
                words(option.label),
                onClick = null,
                value = option.count.takeIf { it > 0 }?.let { ListItemValue(it.toString()) },
                accessory = ListItemAccessory.Toggle(ToggleKind.Checkbox, option.selected) { onDraft(FilterDraftIntent.Toggle(item.slug, option.value)) },
                testTag = SearchTestTags.option(item.slug, option.value),
                event = DraftOnly,
            )
        }
        if (unfolded || shown.size < item.options.size) {
            StapelButton(
                if (unfolded) stapelString(SearchStrings.ShowLess) else stapelString(SearchStrings.ShowAll, "count" to item.options.size),
                { unfolded = !unfolded },
                variant = ButtonVariant.Text,
                testTag = SearchTestTags.fold(item.slug),
                event = Untracked("folds a list of values"),
            )
        }
    }
}

/** A keyboard with the decimal mark on it: the one of [TextFieldKind.Number] has digits only on some devices. */
private object DecimalPad : InputTransformation {
    override val keyboardOptions: KeyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)

    override fun TextFieldBuffer.transformInput() = Unit
}

/** The two ends as typed: the draft holds them the right way round, the fields keep what the person wrote. */
@Composable
private fun Between(item: FilterItem.Between, edition: Int, onDraft: (FilterDraftIntent) -> Unit) {
    val axis = item.axis
    val point = stapelString(SearchStrings.DecimalPoint)
    val decimalComma = point == ","
    fun said(number: String) = groupedNumber(number, amount = axis.core || axis.currency != null || axis.unit != null, point)
    // A number not finished stays as typed.
    fun written(text: String): String {
        val plain = text.filterNot { it.isWhitespace() }
        val read = SearchRange.typed(plain, "", decimalComma).from ?: return plain
        return if (plain.last() in ".,") plain else said(read)
    }
    val from = rememberTextFieldState(item.range?.from?.let(::said).orEmpty())
    val to = rememberTextFieldState(item.range?.to?.let(::said).orEmpty())
    fun typed() = SearchRange.typed(from.text.toString(), to.text.toString(), decimalComma)
    val emit by rememberUpdatedState(onDraft)
    // What the fields say and the draft knows: only the person's own changes are news to it.
    var known by remember { mutableStateOf(typed()) }
    LaunchedEffect(item.slug) {
        snapshotFlow { typed() }.collect {
            if (it == known) return@collect
            known = it
            emit(FilterDraftIntent.Narrow(item.slug, it))
        }
    }
    // A range that cannot be read yet ("1.", "-") is no range, and no reason to touch the text.
    var followed by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(edition) {
        // Fields that come back with their text may find another range than they left.
        val stale = if (followed == null) typed() != (item.range ?: SearchRange()) else followed != edition
        followed = edition
        if (stale) {
            from.setTextAndPlaceCursorAtEnd(item.range?.from?.let(::said).orEmpty())
            to.setTextAndPlaceCursorAtEnd(item.range?.to?.let(::said).orEmpty())
            known = typed()
        }
    }
    val min = axis.min
    val max = axis.max
    val unit = unitOf(axis.unit, axis.currency)
    fun bound(value: Double) = said(plainNumber(value))
    // The thousands are set apart once the person leaves a field: while they type nothing moves under the caret.
    fun Modifier.groupedAfter(field: TextFieldState) = onFocusChanged {
        if (it.hasFocus) return@onFocusChanged
        val now = field.text.toString()
        val next = written(now)
        if (next != now) field.setTextAndPlaceCursorAtEnd(next)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        SectionHeader(
            words(item.label),
            size = SectionHeaderSize.Small,
            description = if (min == null || max == null) null else {
                (if (min == max) bound(min) else stapelString(SearchStrings.Bounds, "min" to bound(min), "max" to bound(max))) + unit?.let { "\u00A0$it" }.orEmpty()
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            StapelTextField(
                from, stapelString(SearchStrings.From), Modifier.weight(1f).groupedAfter(from), TextFieldKind.Number,
                suffix = unit, imeAction = ImeAction.Next, testTag = SearchTestTags.from(item.slug), inputTransformation = DecimalPad,
            )
            StapelTextField(
                to, stapelString(SearchStrings.To), Modifier.weight(1f).groupedAfter(to), TextFieldKind.Number,
                suffix = unit, imeAction = ImeAction.Done, testTag = SearchTestTags.to(item.slug), inputTransformation = DecimalPad,
            )
        }
    }
}
