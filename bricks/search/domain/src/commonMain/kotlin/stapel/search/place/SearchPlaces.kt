package stapel.search.place

import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.search.model.SearchArea

/**
 * A place to search around: a city, a district.
 *
 * @property name what a person calls it.
 * @property lat latitude of the place itself, never of the person.
 * @property lon longitude of the place itself.
 * @property detail what tells it from another of the same name (the region), null when nothing does.
 */
public data class SearchPlace(val name: String, val lat: Double, val lon: Double, val detail: String? = null) {
    /** The place with everything up to [radiusKm] around it, as a search has it. */
    public fun around(radiusKm: Double): SearchArea.Around = SearchArea.Around(lat, lon, radiusKm)
}

/**
 * A place with how far around it to search.
 *
 * @property place the place.
 * @property radiusKm the radius.
 */
public data class PlaceChoice(val place: SearchPlace, val radiusKm: Double = DEFAULT_RADIUS_KM) {
    /** The choice as a search has it. */
    val area: SearchArea.Around get() = place.around(radiusKm)

    /** The radiuses offered. */
    public companion object {
        /** What a place is searched with until a person chooses. */
        public const val DEFAULT_RADIUS_KM: Double = 25.0

        /** The radiuses a person chooses from. */
        public val RADIUSES: List<Double> = listOf(5.0, 10.0, 25.0, 50.0, 100.0)
    }
}

/** What came of asking the device where it is. */
public sealed interface HereAnswer {
    /**
     * The city or district the device is in.
     *
     * @property place the place: its own point, not the device's.
     */
    public data class Found(val place: SearchPlace) : HereAnswer

    /** The person or the system does not let the app know. */
    public data object Denied : HereAnswer

    /** The device's location is switched off, or it has none. */
    public data object SwitchedOff : HereAnswer

    /** The device did not answer in time. */
    public data object TimedOut : HereAnswer

    /** The device answered, and no city is known there (or it could not be asked for). */
    public data object NoCity : HereAnswer
}

/**
 * The places of an app: this library searches around a point and knows neither names nor the device. The host answers
 * from its geocoder and its permissions layer.
 */
public interface SearchPlaces {
    /** The cities and districts called like [text], best first. */
    public suspend fun find(text: String): StapelResult<List<SearchPlace>, StapelError>

    /**
     * The city or district the device is in. Called only when a person asked for it: this is where a host asks for the
     * permission. It answers with the place's own point, so a search never carries where the person is.
     */
    public suspend fun here(): HereAnswer

    /** What the middle of [area] is called, null when it is not known; for a search that came with a link. */
    public suspend fun nameOf(area: SearchArea.Around): String?

    /** The choice a person made last on this device, null for everywhere. */
    public fun last(): PlaceChoice?

    /** Remembers [choice]; null is a choice too: everywhere. */
    public fun remember(choice: PlaceChoice?)
}
