package stapel.search.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.mvi.compose.CollectEffects
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.runtime.Tracking
import stapel.search.model.SearchArea
import stapel.search.model.SearchQuery
import stapel.search.model.SuggestedCategory
import stapel.search.presentation.SearchBoxEffect
import stapel.search.presentation.SearchBoxIntent
import stapel.search.presentation.SearchBoxPresenter
import stapel.search.presentation.SearchBoxState
import stapel.search.ui.internal.BarLine
import stapel.search.ui.internal.barLineTop
import stapel.ui.HandlerRecords
import stapel.ui.PaneMeasure
import stapel.ui.SectionHeader
import stapel.ui.SectionHeaderAction
import stapel.ui.SectionHeaderSize
import stapel.ui.StapelIcon
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelListItem
import stapel.ui.StapelPage
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelTheme
import stapel.ui.skin.LocalStapelBottomChromeInset
import stapel.ui.stapelPlural
import stapel.ui.stapelString
import stapel.ui.tracked

/**
 * The page to type a search on, in an app that installs `SearchBrick`: the field, ready for typing, what was searched for
 * lately while it is empty, and suggestions while a person types, texts and categories apart. The host gives it a page of
 * its own and puts the results in its place ([onSearch]), so Back from them does not return here.
 *
 * @param within the search the text is added to: the one on the page a person came from, or none. Its place is shown and can be
 *   changed or given up here before anything is searched for ([LocalSearchPlaces]).
 * @param onSearch takes the search a person decided on.
 * @param recent what was searched for lately on this device, the newest first; the host keeps it.
 * @param onForget forgets [recent].
 * @param barStart as in [SearchBoard].
 * @param ideas what else to offer while the field is empty: the categories, say.
 */
@Composable
public fun SearchStart(
    within: SearchQuery,
    onSearch: (SearchQuery) -> Unit,
    modifier: Modifier = Modifier,
    recent: List<String> = emptyList(),
    onForget: (() -> Unit)? = null,
    measure: PaneMeasure = PaneMeasure.Wide,
    barStart: Dp? = null,
    ideas: @Composable () -> Unit = {},
) {
    val presenter = rememberPresenter<SearchBoxPresenter>(within, within.text)
    val state by presenter.collectState()
    // The place is chosen on the page itself, so it is kept beside the search and joins whatever is searched for.
    var place by rememberSaveable(within) { mutableStateOf(SearchQuery(area = within.area).toQueryString()) }
    val area = SearchQuery.parse(place).area
    presenter.CollectEffects { effect -> if (effect is SearchBoxEffect.Search) onSearch(effect.query.withArea(area)) }
    SearchStartContent(state, within.withArea(area), presenter::dispatch, onSearch, { place = SearchQuery(area = it).toQueryString() }, modifier, recent, onForget, measure, barStart, ideas)
}

/**
 * [SearchStart] without its presenter.
 *
 * @param onArea takes the place a person chose, null for everywhere.
 */
@Composable
public fun SearchStartContent(
    state: SearchBoxState,
    within: SearchQuery,
    onIntent: (SearchBoxIntent) -> Unit,
    onSearch: (SearchQuery) -> Unit,
    onArea: (SearchArea?) -> Unit,
    modifier: Modifier = Modifier,
    recent: List<String> = emptyList(),
    onForget: (() -> Unit)? = null,
    measure: PaneMeasure = PaneMeasure.Wide,
    barStart: Dp? = null,
    ideas: @Composable () -> Unit = {},
) {
    val field = rememberTextFieldState(state.input)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // The search is on its way when the presenter empties its field: this page is about to go.
    FollowInput(field, state.input, 0) { onIntent(SearchBoxIntent.Type(it)) }
    val submit = tracked(SearchUiEvents.BoxSubmitted) { onIntent(SearchBoxIntent.Submit(field.text.toString())) }
    val spacing = StapelTheme.spacing
    StapelPage(modifier.testTag(SearchTestTags.START), measure = measure, scrollable = false, edgeToEdge = true) {
        StapelScreenTitle(if (barStart != null) "" else stapelString(SearchStrings.Title))
        Column(Modifier.fillMaxSize().padding(horizontal = StapelTheme.layout.pageGutter).padding(top = barLineTop(shared = barStart != null))) {
            BarLine(barStart ?: 0.dp) { CompactField(field, submit, Modifier.focusRequester(focus)) }
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(top = spacing.s2, bottom = LocalStapelBottomChromeInset.current + spacing.s4),
                verticalArrangement = Arrangement.spacedBy(spacing.s3),
            ) {
                Row(Modifier.fillMaxWidth()) { PlaceChip(within.area, searches = false, onArea) }
                val typed = field.text.toString().trim()
                if (typed.isEmpty()) {
                    if (recent.isNotEmpty()) Recent(recent, onForget) { onSearch(within.withText(it)) }
                    ideas()
                } else {
                    Typed(typed, within, state, submit, onIntent, onSearch)
                }
            }
        }
    }
}

@Composable
private fun Recent(recent: List<String>, onForget: (() -> Unit)?, onTake: (String) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(
            stapelString(SearchStrings.Recent), size = SectionHeaderSize.Small,
            action = onForget?.let { SectionHeaderAction.Link(stapelString(SearchStrings.RecentClear), it, SearchUiEvents.RecentCleared) },
        )
        recent.forEachIndexed { index, text -> Line(text, StapelIconIds.RotateCcw, SearchTestTags.recent(index), SearchUiEvents.RecentTaken) { onTake(text) } }
    }
}

/** The text as it is, then the texts and the categories it may mean. The first rows are there before any answer, so the offers push nothing. */
@Composable
private fun Typed(
    typed: String,
    within: SearchQuery,
    state: SearchBoxState,
    submit: () -> Unit,
    onIntent: (SearchBoxIntent) -> Unit,
    onSearch: (SearchQuery) -> Unit,
) {
    val category = within.category?.let { LocalSearchCategoryNames.current.name(it) }
    val narrowed = within.category != null || within.filterCount > 0 || within.area != null
    val offers = state.suggestions
    val taken = SearchUiEvents.SuggestionTaken
    Column(Modifier.fillMaxWidth()) {
        Line(
            if (category == null) stapelString(SearchStrings.LookFor, "text" to typed) else stapelString(SearchStrings.LookForIn, "text" to typed, "category" to category),
            StapelIconIds.Search, SearchTestTags.START_TEXT, HandlerRecords, onClick = submit,
        )
        if (narrowed) {
            Line(stapelString(SearchStrings.LookEverywhere, "text" to typed), StapelIconIds.Search, SearchTestTags.START_EVERYWHERE, taken.with("kind" to "everywhere")) {
                onSearch(SearchQuery(type = within.type, text = typed, language = within.language))
            }
        }
        offers.terms.filterNot { it.equals(typed, ignoreCase = true) }.forEachIndexed { index, term ->
            Line(term, StapelIconIds.Search, SearchTestTags.term(index), taken.with("kind" to "text")) { onIntent(SearchBoxIntent.Submit(term)) }
        }
    }
    // A category known to have nothing is no way on.
    val categories = offers.categories.filter { it.count != 0 }
    if (categories.isNotEmpty()) {
        Column(Modifier.fillMaxWidth()) {
            SectionHeader(stapelString(SearchStrings.Sections), size = SectionHeaderSize.Small)
            for (offer in categories) {
                val path = offer.whereItIs(categories).takeIf { it.isNotEmpty() }?.joinToString(" › ")
                val count = offer.count?.let { stapelPlural(SearchStrings.SectionCount, it.toLong()) }
                Line(
                    offer.name, StapelIconIds.Apps, SearchTestTags.category(offer.id), taken.with("kind" to "category"),
                    supporting = listOfNotNull(count, path).joinToString(" · ").ifEmpty { null },
                ) { onIntent(SearchBoxIntent.Enter(offer)) }
            }
        }
    }
}

/** Where a category stands. Of several with one name only what tells them apart is said, not the beginning they share. */
private fun SuggestedCategory.whereItIs(among: List<SuggestedCategory>): List<String> {
    val above = path.dropLast(1)
    val namesakes = among.filter { it.id != id && it.name == name }.map { it.path.dropLast(1) }
    if (namesakes.isEmpty()) return above
    val shared = above.indices.takeWhile { i -> namesakes.all { it.getOrNull(i) == above[i] } }.size
    return above.drop(shared).ifEmpty { above }
}

/** One thing to search for. */
@Composable
private fun Line(text: String, icon: StapelIcon, testTag: String, event: Tracking, supporting: String? = null, onClick: () -> Unit) {
    StapelListItem(
        text,
        supporting = supporting,
        leading = { StapelIconView(icon, null, size = 20.dp, tint = StapelTheme.colors.textMuted) },
        onClick = onClick,
        headlineMaxLines = 2,
        supportingMaxLines = 2,
        testTag = testTag,
        event = event,
    )
}
