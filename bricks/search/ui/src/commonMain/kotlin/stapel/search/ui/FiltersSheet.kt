package stapel.search.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.drop
import stapel.i18n.CoreUiStrings
import stapel.runtime.Untracked
import stapel.search.facet.FilterItem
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
 * @param only the one filter to show; null for all of them, and while the search has no such filter.
 */
@Composable
internal fun FiltersSheet(draft: FilterDraftState, onDraft: (FilterDraftIntent) -> Unit, only: String? = null) {
    val alone = only?.let { slug -> draft.items.firstOrNull { it.slug == slug } }
    val picked = draft.draft.filterCount
    StapelDialog(
        onDismiss = { onDraft(FilterDraftIntent.Cancel) },
        dismissLabel = stapelString(SearchStrings.FiltersClose),
        title = alone?.let { words(it.label) } ?: stapelString(SearchStrings.Filters),
        testTag = SearchTestTags.SHEET,
        footer = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (picked > 0 && alone == null) {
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
        FilterPanel(draft, onDraft, only = alone?.slug, modifier = Modifier.heightIn(max = PanelMaxHeight).verticalScroll(rememberScrollState()))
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
    FilterPanel(draft, onDraft, only = null, modifier = modifier)
}

/** [FilterPanel] of the one filter [only], or of all of them; one alone is named by what is around it. */
@Composable
internal fun FilterPanel(draft: FilterDraftState, onDraft: (FilterDraftIntent) -> Unit, only: String?, modifier: Modifier) {
    if (draft.describing) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { StapelProgress(label = stapelString(CoreUiStrings.Loading)) }
        return
    }
    val items = draft.items.filter { only == null || it.slug == only }
    val error = draft.error
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s4)) {
        if (error != null) {
            ErrorState(
                error,
                Modifier.fillMaxWidth(),
                retry = TrackedAction({ onDraft(FilterDraftIntent.Retry) }, SearchUiEvents.LoadRetried.with("part" to "filters")),
                testTag = SearchTestTags.FILTERS_ERROR,
            )
        } else if (items.isEmpty()) {
            EmptyState(stapelString(SearchStrings.NoFilters))
        }
        for (item in items) {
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

/** The two ends as typed: the draft holds them the right way round, the fields keep what the person wrote. */
@Composable
private fun Between(item: FilterItem.Between, edition: Int, onDraft: (FilterDraftIntent) -> Unit) {
    val axis = item.axis
    fun written(number: String?) = number.orEmpty().filterNot { it.isWhitespace() }.let { groupedNumber(it, amount = axis.core || axis.currency != null || axis.unit != null) }
    val from = rememberTextFieldState(written(item.range?.from))
    val to = rememberTextFieldState(written(item.range?.to))
    val emit by rememberUpdatedState(onDraft)
    LaunchedEffect(item.slug) {
        snapshotFlow { SearchRange.typed(from.text.toString(), to.text.toString()) }.drop(1).collect { emit(FilterDraftIntent.Narrow(item.slug, it)) }
    }
    // A range that cannot be read yet ("1.", "-") is no range, and no reason to touch the text.
    var followed by rememberSaveable { mutableIntStateOf(edition) }
    LaunchedEffect(edition) {
        if (followed != edition) {
            followed = edition
            from.setTextAndPlaceCursorAtEnd(written(item.range?.from))
            to.setTextAndPlaceCursorAtEnd(written(item.range?.to))
        }
    }
    val min = axis.min
    val max = axis.max
    val unit = unitOf(axis.unit, axis.currency)
    fun bound(value: Double) = written(plainNumber(value))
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
                stapelString(SearchStrings.Bounds, "min" to bound(min), "max" to bound(max)) + unit?.let { "\u00A0$it" }.orEmpty()
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            StapelTextField(
                from, stapelString(SearchStrings.From), Modifier.weight(1f).groupedAfter(from), TextFieldKind.Number,
                suffix = unit, imeAction = ImeAction.Next, testTag = SearchTestTags.from(item.slug),
            )
            StapelTextField(
                to, stapelString(SearchStrings.To), Modifier.weight(1f).groupedAfter(to), TextFieldKind.Number,
                suffix = unit, imeAction = ImeAction.Done, testTag = SearchTestTags.to(item.slug),
            )
        }
    }
}
