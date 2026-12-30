package stapel.search.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the search screens record when a person acts. What a person typed is never recorded. */
public object SearchUiEvents : EventCatalog("search") {
    /** A suggestion was taken. */
    public val SuggestionTaken: StapelEvent = event("search.suggestion.taken", "A suggestion under the search field was taken", "kind" to "text or category")

    /** A search was started from a field outside the search page. */
    public val BoxSubmitted: StapelEvent = event("search.box.submitted", "A search was started from a field on another page")

    /** The page to type a search on was asked for. */
    public val FieldOpened: StapelEvent = event("search.field.opened", "The page to type a search on was opened from a field")

    /** A recent search was started again. */
    public val RecentTaken: StapelEvent = event("search.recent.taken", "A recent search was started again")

    /** The recent searches were forgotten. */
    public val RecentCleared: StapelEvent = event("search.recent.cleared", "The recent searches were forgotten")

    /** A result was opened. */
    public val ResultOpened: StapelEvent = event("search.result.opened", "A result was opened", "id" to "The document's key", "promoted" to "Whether it is a paid placement")

    /** The filters were opened. */
    public val FiltersOpened: StapelEvent = event("search.filters.opened", "The filters were opened")

    /** The filters were applied. */
    public val FiltersApplied: StapelEvent = event("search.filters.applied", "The chosen filters were applied", "count" to "How many are set")

    /** A category holding results was entered. */
    public val SectionEntered: StapelEvent = event("search.section.entered", "A category offered over the results was entered")

    /** The place to search around was chosen. */
    public val PlaceChosen: StapelEvent = event("search.place.chosen", "The place to search around was chosen", "place" to "everywhere or around", "km" to "How far around it")

    /** The device was asked where it is. */
    public val PlaceAsked: StapelEvent = event("search.place.asked", "The city the device is in was asked for")

    /** Every filter was taken off. */
    public val FiltersCleared: StapelEvent = event("search.filters.cleared", "Every filter was taken off", "from" to "results, sheet, rail or empty")

    /** One filter was taken off. */
    public val FilterRemoved: StapelEvent = event("search.filter.removed", "One filter was taken off", "filter" to "The feature, or place")

    /** The order was chosen. */
    public val SortChosen: StapelEvent = event("search.sort.chosen", "The order of the results was chosen", "sort" to "The order")

    /** The results were read again by hand. */
    public val Refreshed: StapelEvent = event("search.results.refreshed", "The results were read again")

    /** A failed read was started again. */
    public val LoadRetried: StapelEvent = event("search.load.retried", "A failed search was started again", "part" to "first, refresh, next, filters or places")
}
