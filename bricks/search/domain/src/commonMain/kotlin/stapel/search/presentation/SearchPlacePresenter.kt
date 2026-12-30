package stapel.search.presentation

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.search.place.HereAnswer
import stapel.search.place.PlaceChoice
import stapel.search.place.SearchPlace
import stapel.search.place.SearchPlaces
import kotlin.time.Duration.Companion.milliseconds

/**
 * State of [SearchPlacePresenter].
 *
 * @property input what stands in the field.
 * @property inputEdition goes up whenever [input] was set by anything but typing.
 * @property found the places offered for [input].
 * @property finding whether they are being looked for.
 * @property nothing whether no place is called like [input].
 * @property error why the places could not be looked for.
 * @property place the place chosen, null while none is.
 * @property radiusKm how far around it.
 * @property locating whether the device is being asked where it is.
 * @property trouble why the device's place is not known; never [HereAnswer.Found].
 */
public data class SearchPlaceState(
    val input: String = "",
    val inputEdition: Int = 0,
    val found: List<SearchPlace> = emptyList(),
    val finding: Boolean = false,
    val nothing: Boolean = false,
    val error: StapelError? = null,
    val place: SearchPlace? = null,
    val radiusKm: Double = PlaceChoice.DEFAULT_RADIUS_KM,
    val locating: Boolean = false,
    val trouble: HereAnswer? = null,
) {
    /** What the person has chosen so far. */
    val choice: PlaceChoice? get() = place?.let { PlaceChoice(it, radiusKm) }
}

/** Intents of [SearchPlacePresenter]. */
public sealed interface SearchPlaceIntent {
    /** The text in the field changed; the places are looked for once the typing pauses. */
    public data class Type(
        /** The whole text. */
        val text: String,
    ) : SearchPlaceIntent

    /** Takes [place]. */
    public data class Pick(
        /** The place. */
        val place: SearchPlace,
    ) : SearchPlaceIntent

    /** Searches up to [km] around the place. */
    public data class Radius(
        /** Kilometres. */
        val km: Double,
    ) : SearchPlaceIntent

    /** Asks the device where it is: the person pressed the button that says so. */
    public data object Here : SearchPlaceIntent

    /** Looks for the typed place again, after that failed. */
    public data object Retry : SearchPlaceIntent
}

/**
 * Choosing where to search: a place by its name or the city the device is in, and a radius. Nothing is searched for
 * here: the host takes [SearchPlaceState.choice] when the person confirms it. The latest typing wins, and so does
 * whatever the person did after asking the device.
 *
 * @param current what is chosen when it opens, null for everywhere.
 */
public class SearchPlacePresenter(
    private val places: SearchPlaces,
    context: PresenterContext,
    current: PlaceChoice? = null,
) : Presenter<SearchPlaceState, SearchPlaceIntent, Nothing>(
    SearchPlaceState(input = current?.place?.name.orEmpty(), place = current?.place, radiusKm = current?.radiusKm ?: PlaceChoice.DEFAULT_RADIUS_KM),
    context,
) {
    override suspend fun handle(intent: SearchPlaceIntent) {
        when (intent) {
            is SearchPlaceIntent.Type -> type(intent.text)
            is SearchPlaceIntent.Pick -> pick(intent.place)
            is SearchPlaceIntent.Radius -> reduce { copy(radiusKm = intent.km) }
            SearchPlaceIntent.Here -> here()
            SearchPlaceIntent.Retry -> look(state.value.input)
        }
    }

    private fun type(text: String) {
        if (text == state.value.input) return
        launch(HERE) {}
        // A name being changed is no longer the place that was chosen.
        reduce { copy(input = text, place = null, locating = false, trouble = null) }
        look(text)
    }

    private fun look(text: String) {
        val asked = text.trim()
        if (asked.length < FIND_FROM) {
            launch(FIND) {}
            reduce { copy(found = emptyList(), finding = false, nothing = false, error = null) }
            return
        }
        reduce { copy(finding = true, nothing = false, error = null) }
        launch(FIND) {
            delay(FIND_PAUSE)
            val answer = places.find(asked)
            currentCoroutineContext().ensureActive()
            reduce {
                when (answer) {
                    is StapelResult.Ok -> copy(found = answer.value, finding = false, nothing = answer.value.isEmpty())
                    is StapelResult.Err -> copy(found = emptyList(), finding = false, error = answer.error)
                }
            }
        }
    }

    private fun pick(place: SearchPlace) {
        launch(FIND) {}
        launch(HERE) {}
        reduce {
            copy(
                input = place.name, inputEdition = inputEdition + 1, found = emptyList(), finding = false, nothing = false, error = null,
                place = place, locating = false, trouble = null,
            )
        }
    }

    private fun here() {
        if (state.value.locating) return
        reduce { copy(locating = true, trouble = null) }
        launch(HERE) {
            val answer = places.here()
            currentCoroutineContext().ensureActive()
            if (answer is HereAnswer.Found) pick(answer.place) else reduce { copy(locating = false, trouble = answer) }
        }
    }

    private companion object {
        const val FIND = "find"
        const val HERE = "here"

        /** Shorter names match half the map. */
        const val FIND_FROM = 2
        val FIND_PAUSE = 300.milliseconds
    }
}
