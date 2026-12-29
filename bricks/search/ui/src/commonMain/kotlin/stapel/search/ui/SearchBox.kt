package stapel.search.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import stapel.mvi.compose.CollectEffects
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.navigation.compose.LocalNavigator
import stapel.search.model.SearchQuery
import stapel.search.presentation.SearchBoxEffect
import stapel.search.presentation.SearchBoxIntent
import stapel.search.presentation.SearchBoxPresenter
import stapel.search.presentation.SearchBoxState
import stapel.ui.HandlerRecords
import stapel.ui.StapelIconIds
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.skin.IconButtonSpec
import stapel.ui.stapelString
import stapel.ui.tracked

/** With less room than this under the field the suggestions go where there is more. */
private val SuggestionsMinHeight = 160.dp

/**
 * A search field for a host's own page (a home screen) in an app that installs `SearchBrick`: suggestions while a
 * person types, and the search page on a submit or a picked suggestion.
 *
 * It takes the same height whatever happens in it, and the suggestions lie over the page: nothing under it moves.
 *
 * @param within the search the text is added to, e.g. a category to search inside.
 * @param onSearch takes the search a person decided on; null opens the brick's search page.
 * @param compact one line without a label above it, for a bar beside other controls.
 */
@Composable
public fun SearchBox(
    modifier: Modifier = Modifier,
    within: SearchQuery = SearchQuery(),
    onSearch: ((SearchQuery) -> Unit)? = null,
    compact: Boolean = false,
) {
    val presenter = rememberPresenter<SearchBoxPresenter>(within)
    val state by presenter.collectState()
    val open = onSearch ?: LocalNavigator.current.let { navigator -> { query -> navigator.navigate(SearchRoute.of(query)) } }
    presenter.CollectEffects { effect -> if (effect is SearchBoxEffect.Search) open(effect.query) }
    SearchBoxContent(state, presenter::dispatch, modifier, compact)
}

/** [SearchBox] without its presenter. */
@Composable
public fun SearchBoxContent(state: SearchBoxState, onIntent: (SearchBoxIntent) -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val field = rememberTextFieldState(state.input)
    val focus = LocalFocusManager.current
    fun take(intent: SearchBoxIntent) {
        onIntent(intent)
        focus.clearFocus()
    }
    FollowInput(field, state.input, state.inputEdition) { onIntent(SearchBoxIntent.Type(it)) }
    val submit = tracked(SearchUiEvents.BoxSubmitted) { take(SearchBoxIntent.Submit(field.text.toString())) }
    var anchor by remember { mutableStateOf(IntRect.Zero) }
    Box(modifier.fillMaxWidth().onGloballyPositioned { anchor = it.boundsInWindow().roundToIntRect() }) {
        if (compact) CompactField(field, submit, Modifier.escapeHides(!state.suggestions.isEmpty) { onIntent(SearchBoxIntent.HideSuggestions) })
        else StapelTextField(
            field,
            label = stapelString(SearchStrings.Field),
            modifier = Modifier.fillMaxWidth().keepsHeight().escapeHides(!state.suggestions.isEmpty) { onIntent(SearchBoxIntent.HideSuggestions) },
            placeholder = stapelString(SearchStrings.Placeholder),
            // Always there: a button that comes with the first letter would make the field grow.
            trailingAction = IconButtonSpec(
                StapelIconIds.Search, stapelString(SearchStrings.Submit), submit, testTag = SearchTestTags.SUBMIT, event = HandlerRecords,
            ),
            imeAction = ImeAction.Search,
            onImeAction = submit,
            testTag = SearchTestTags.FIELD,
        )
        if (!state.suggestions.isEmpty) {
            val density = LocalDensity.current
            val below = LocalWindowInfo.current.containerSize.height - WindowInsets.ime.getBottom(density) - anchor.bottom
            val under = with(density) { below.toDp() } >= SuggestionsMinHeight || below >= anchor.top
            Popup(
                remember(under) { AgainstField(under) },
                onDismissRequest = { onIntent(SearchBoxIntent.HideSuggestions) },
                // The field keeps the focus: a person types on.
                properties = PopupProperties(focusable = false),
            ) {
                val room = with(density) { (if (under) below else anchor.top).toDp() }
                Box(Modifier.width(with(density) { anchor.width.toDp() })) {
                    Offers(
                        state.suggestions, minOf(SuggestionsMaxHeight, room).coerceAtLeast(0.dp),
                        onCategory = { take(SearchBoxIntent.Enter(it)) }, onTerm = { take(SearchBoxIntent.Submit(it)) },
                    )
                }
            }
        }
    }
}

/** Stays as tall as it once was: a skin may draw a field with text a little lower than an empty one. */
@Composable
private fun Modifier.keepsHeight(): Modifier {
    val density = LocalDensity.current
    val skin = StapelTheme.skin
    val tallest = remember(density, skin) { intArrayOf(0) }
    return layout { measurable, constraints ->
        val field = measurable.measure(constraints)
        tallest[0] = maxOf(tallest[0], field.height)
        layout(field.width, tallest[0]) { field.place(0, 0) }
    }
}

/** Right [under] the field, else right over it. */
private class AgainstField(private val under: Boolean) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset =
        IntOffset(anchorBounds.left, if (under) anchorBounds.bottom else anchorBounds.top - popupContentSize.height)
}
