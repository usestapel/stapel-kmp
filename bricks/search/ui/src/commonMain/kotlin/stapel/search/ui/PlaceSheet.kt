package stapel.search.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import stapel.mvi.compose.collectState
import stapel.mvi.compose.rememberPresenter
import stapel.runtime.Untracked
import stapel.search.model.SearchArea
import stapel.search.place.HereAnswer
import stapel.search.place.PlaceChoice
import stapel.search.place.SearchPlace
import stapel.search.place.SearchPlaces
import stapel.search.presentation.SearchPlaceIntent
import stapel.search.presentation.SearchPlacePresenter
import stapel.search.presentation.SearchPlaceState
import stapel.search.ui.internal.placeCaption
import stapel.search.ui.internal.plainNumber
import stapel.ui.ErrorState
import stapel.ui.SectionHeader
import stapel.ui.SectionHeaderSize
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelChip
import stapel.ui.StapelDialog
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelListItem
import stapel.ui.StapelProgress
import stapel.ui.StapelText
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ProgressKind
import stapel.ui.StapelTone
import stapel.ui.skin.TextFieldKind
import stapel.ui.stapelString
import stapel.ui.tracked

/** The sheet keeps its height whatever is found: nothing jumps under a finger. */
private val SheetHeight = 340.dp

private val SheetOnly = Untracked("a change inside the sheet; searching there records")

/**
 * The button of the place a search goes around, or of everywhere: a press opens the choice, the cross gives the place up.
 * A place in force is always written on it. Without [LocalSearchPlaces] nothing can be chosen, and only a place in force is shown.
 *
 * @param area the place in force, null for everywhere.
 * @param searches whether choosing a place searches there at once.
 * @param onArea takes the next place; the host is told to remember it.
 */
@Composable
internal fun PlaceChip(area: SearchArea?, searches: Boolean = true, onArea: (SearchArea?) -> Unit) {
    val places = LocalSearchPlaces.current
    if (area == null && places == null) return
    var opened by rememberSaveable { mutableIntStateOf(0) }
    var open by rememberSaveable { mutableStateOf(false) }
    fun take(choice: PlaceChoice?) {
        open = false
        places?.remember(choice)
        onArea(choice?.area)
    }
    val name = if (area == null) stapelString(SearchStrings.PlaceEverywhere) else placeCaption(area)
    StapelChip(
        name,
        selected = area != null,
        onClick = places?.let {
            {
                opened++
                open = true
            }
        },
        leadingIcon = StapelIconIds.MapPin,
        onRemove = area?.let { tracked(SearchUiEvents.FilterRemoved.with("filter" to "place")) { take(null) } },
        removeLabel = stapelString(SearchStrings.FilterRemove, "filter" to name),
        testTag = SearchTestTags.PLACE,
        event = Untracked("opens the choice; choosing records"),
    )
    if (open && places != null) {
        val current by produceState<PlaceChoice?>(null, area) { value = (area as? SearchArea.Around)?.let { places.choiceOf(it) } }
        // A sheet over a place waits for its name, so the field does not fill itself under the person's hands.
        if (area !is SearchArea.Around || current != null) PlaceSheet(places, current, opened, searches, ::take) { open = false }
    }
}

private suspend fun SearchPlaces.choiceOf(area: SearchArea.Around): PlaceChoice =
    last()?.takeIf { it.area == area } ?: PlaceChoice(SearchPlace(nameOf(area).orEmpty(), area.lat, area.lon), area.radiusKm ?: PlaceChoice.DEFAULT_RADIUS_KM)

/** The choice of a place: a city or a district by its name, the one the device is in, and how far around it. */
@Composable
private fun PlaceSheet(places: SearchPlaces, current: PlaceChoice?, opened: Int, searches: Boolean, onTake: (PlaceChoice?) -> Unit, onDismiss: () -> Unit) {
    val presenter = rememberPresenter<SearchPlacePresenter>(places, current, opened)
    val state by presenter.collectState()
    PlaceSheetContent(state, presenter::dispatch, onTake, onDismiss, searches)
}

@Composable
internal fun PlaceSheetContent(state: SearchPlaceState, onIntent: (SearchPlaceIntent) -> Unit, onTake: (PlaceChoice?) -> Unit, onDismiss: () -> Unit, searches: Boolean = true) {
    val field = rememberTextFieldState(state.input)
    val focus = LocalFocusManager.current
    FollowInput(field, state.input, state.inputEdition) { onIntent(SearchPlaceIntent.Type(it)) }
    fun pick(place: SearchPlace) {
        focus.clearFocus()
        onIntent(SearchPlaceIntent.Pick(place))
    }
    StapelDialog(
        onDismiss = onDismiss,
        dismissLabel = stapelString(SearchStrings.PlaceClose),
        title = stapelString(SearchStrings.PlaceTitle),
        testTag = SearchTestTags.PLACE_SHEET,
        footer = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2), verticalAlignment = Alignment.CenterVertically) {
                StapelButton(
                    stapelString(SearchStrings.PlaceEverywhere), { onTake(null) }, variant = ButtonVariant.Text,
                    testTag = SearchTestTags.PLACE_EVERYWHERE, event = SearchUiEvents.PlaceChosen.with("place" to "everywhere"),
                )
                StapelButton(
                    stapelString(if (searches) SearchStrings.PlaceApply else SearchStrings.PlaceChoose), { state.choice?.let(onTake) }, Modifier.weight(1f), fillWidth = true, enabled = state.choice != null,
                    testTag = SearchTestTags.PLACE_APPLY, event = SearchUiEvents.PlaceChosen.with("place" to "around", "km" to plainNumber(state.radiusKm)),
                )
            }
        },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = SheetHeight, max = SheetHeight).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3),
        ) {
            StapelTextField(
                field,
                label = stapelString(SearchStrings.PlaceField),
                modifier = Modifier.fillMaxWidth(),
                kind = TextFieldKind.Search,
                leadingIcon = StapelIconIds.MapPin,
                imeAction = ImeAction.Done,
                onImeAction = { state.found.firstOrNull()?.let(::pick) },
                testTag = SearchTestTags.PLACE_FIELD,
            )
            if (state.place == null && (state.finding || state.nothing || state.error != null || state.found.isNotEmpty())) Found(state, onIntent, ::pick)
            else Around(state, onIntent)
        }
    }
}

@Composable
private fun Found(state: SearchPlaceState, onIntent: (SearchPlaceIntent) -> Unit, onPick: (SearchPlace) -> Unit) {
    val error = state.error
    when {
        error != null -> ErrorState(
            error, Modifier.fillMaxWidth(),
            retry = TrackedAction({ onIntent(SearchPlaceIntent.Retry) }, SearchUiEvents.LoadRetried.with("part" to "places")),
        )
        state.nothing -> StapelText(stapelString(SearchStrings.PlaceNothing), color = StapelTheme.colors.textMuted)
        state.found.isEmpty() -> StapelProgress(ProgressKind.Skeleton, Modifier.fillMaxWidth(), lines = 3)
        // The names found before stay while the next ones are looked for.
        else -> Column(Modifier.fillMaxWidth()) {
            state.found.forEachIndexed { index, place ->
                StapelListItem(place.name, supporting = place.detail, onClick = { onPick(place) }, testTag = SearchTestTags.place(index), event = SheetOnly)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Around(state: SearchPlaceState, onIntent: (SearchPlaceIntent) -> Unit) {
    StapelListItem(
        stapelString(if (state.locating) SearchStrings.PlaceLocating else SearchStrings.PlaceHere),
        leading = { StapelIconView(StapelIconIds.Target, null, size = 20.dp, tint = StapelTheme.colors.textMuted) },
        onClick = { onIntent(SearchPlaceIntent.Here) },
        enabled = !state.locating,
        testTag = SearchTestTags.PLACE_HERE,
        event = SearchUiEvents.PlaceAsked,
    )
    val trouble = when (state.trouble) {
        HereAnswer.Denied -> SearchStrings.PlaceDenied
        HereAnswer.SwitchedOff -> SearchStrings.PlaceSwitchedOff
        HereAnswer.TimedOut -> SearchStrings.PlaceTimedOut
        HereAnswer.NoCity -> SearchStrings.PlaceNoCity
        is HereAnswer.Found, null -> null
    }
    if (trouble != null) StapelBanner(StapelTone.Warning, stapelString(trouble), Modifier.fillMaxWidth(), testTag = SearchTestTags.PLACE_TROUBLE)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
        SectionHeader(stapelString(SearchStrings.PlaceRadius), size = SectionHeaderSize.Small)
        // A radius that came with a link is offered too.
        val offered = remember(state.radiusKm) { (PlaceChoice.RADIUSES + state.radiusKm).distinct().sorted() }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            for (km in offered) {
                StapelChip(
                    stapelString(SearchStrings.PlaceKm, "km" to plainNumber(km)), selected = km == state.radiusKm,
                    onClick = { onIntent(SearchPlaceIntent.Radius(km)) }, testTag = SearchTestTags.radius(plainNumber(km)), event = SheetOnly,
                )
            }
        }
    }
}
