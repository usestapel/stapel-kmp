package stapel.search.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import stapel.search.model.SearchSuggestions
import stapel.search.model.SuggestedCategory
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchState
import stapel.ui.SectionHeader
import stapel.ui.SectionHeaderSize
import stapel.ui.StapelIconIds
import stapel.ui.StapelListItem
import stapel.ui.StapelSurface
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.skin.ElevationStep
import stapel.ui.skin.ListItemValue
import stapel.ui.skin.SurfaceTone
import stapel.ui.skin.TextFieldKind
import stapel.ui.stapelPlural
import stapel.ui.stapelString

/** The suggestions scroll beyond this, so some of the page stays in sight. */
internal val SuggestionsMaxHeight = 360.dp

/** The search field. The person's text is the field's own; the state's replaces it only when it was set elsewhere. */
@Composable
internal fun SearchField(state: SearchState, onIntent: (SearchIntent) -> Unit, modifier: Modifier = Modifier) {
    val field = rememberTextFieldState(state.input)
    val focus = LocalFocusManager.current
    FollowInput(field, state.input, state.inputEdition) { onIntent(SearchIntent.Type(it)) }
    StapelTextField(
        field,
        label = stapelString(SearchStrings.Field),
        modifier = modifier.fillMaxWidth().escapeHides(!state.suggestions.isEmpty) { onIntent(SearchIntent.HideSuggestions) },
        kind = TextFieldKind.Search,
        placeholder = stapelString(SearchStrings.Placeholder),
        leadingIcon = StapelIconIds.Search,
        imeAction = ImeAction.Search,
        onImeAction = {
            onIntent(SearchIntent.Submit(field.text.toString()))
            focus.clearFocus()
        },
        testTag = SearchTestTags.FIELD,
    )
}

/** Keeps [field] and the presenter's text the same: a person's text goes to [onType], [input] is taken when [edition] says it was set elsewhere. */
@Composable
internal fun FollowInput(field: TextFieldState, input: String, edition: Int, onType: (String) -> Unit) {
    val emit by rememberUpdatedState(onType)
    val known by rememberUpdatedState(input)
    LaunchedEffect(edition) {
        if (field.text.toString() != known) field.setTextAndPlaceCursorAtEnd(known)
    }
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { if (it != known) emit(it) }
    }
}

/** Escape puts the suggestions away while there are [any]; otherwise it is nobody's here. */
internal fun Modifier.escapeHides(any: Boolean, onHide: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    val hides = event.key == Key.Escape && any
    if (hides && event.type == KeyEventType.KeyDown) onHide()
    hides
}

/** The suggestions over [content]; a tap beside them puts them away. */
@Composable
internal fun Suggested(state: SearchState, onIntent: (SearchIntent) -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val focus = LocalFocusManager.current
    fun take(intent: SearchIntent) {
        onIntent(intent)
        focus.clearFocus()
    }
    Box(modifier) {
        content()
        if (!state.suggestions.isEmpty) {
            val hide by rememberUpdatedState { onIntent(SearchIntent.HideSuggestions) }
            @Suppress("StapelUntrackedInteraction") // Putting the suggestions away chooses nothing.
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { hide() } })
            Offers(state.suggestions, SuggestionsMaxHeight, onCategory = { take(SearchIntent.Enter(it)) }, onTerm = { take(SearchIntent.Submit(it)) })
        }
    }
}

/** The list of [suggestions], as high as [maxHeight] at most; it scrolls beyond that. */
@Composable
internal fun Offers(suggestions: SearchSuggestions, maxHeight: Dp, onCategory: (SuggestedCategory) -> Unit, onTerm: (String) -> Unit) {
    StapelSurface(Modifier.fillMaxWidth(), tone = SurfaceTone.Overlay, elevation = ElevationStep.Medium, bordered = true, testTag = SearchTestTags.SUGGESTIONS) {
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(StapelTheme.spacing.s2)) {
            if (suggestions.categories.isNotEmpty()) {
                SectionHeader(stapelString(SearchStrings.Sections), size = SectionHeaderSize.Small)
                suggestions.categories.forEach { SuggestedSection(it) { onCategory(it) } }
            }
            if (suggestions.terms.isNotEmpty()) {
                SectionHeader(stapelString(SearchStrings.Suggestions), size = SectionHeaderSize.Small)
                suggestions.terms.forEachIndexed { index, term ->
                    StapelListItem(
                        term,
                        onClick = { onTerm(term) },
                        testTag = SearchTestTags.term(index),
                        event = SearchUiEvents.SuggestionTaken.with("kind" to "text"),
                    )
                }
            }
        }
    }
}

@Composable
private fun SuggestedSection(category: SuggestedCategory, onTake: () -> Unit) {
    StapelListItem(
        category.name,
        // Several categories may share a name; the path tells them apart.
        supporting = category.path.dropLast(1).takeIf { it.isNotEmpty() }?.joinToString(" / "),
        onClick = onTake,
        testTag = SearchTestTags.category(category.id),
        value = category.count?.let { ListItemValue(stapelPlural(SearchStrings.SectionCount, it.toLong())) },
        event = SearchUiEvents.SuggestionTaken.with("kind" to "category"),
    )
}
