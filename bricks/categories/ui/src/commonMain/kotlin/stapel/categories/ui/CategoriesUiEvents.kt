package stapel.categories.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the catalogue screens record when a person acts. */
public object CategoriesUiEvents : EventCatalog("categories") {
    /** A category was opened. */
    public val CategoryOpened: StapelEvent = event(
        "categories.category.opened",
        "A category was opened from a tile, a filter row or the path",
        "slug" to "The category's address",
        "from" to "tile, filter or path",
    )

    /** A feed was narrowed to a value of its category. */
    public val ValueSelected: StapelEvent = event(
        "categories.value.selected",
        "A feed was narrowed to one value, or widened to all",
        "value" to "The option code, or all",
    )

    /** The person went back to the catalogue from an address with no category. */
    public val CatalogReturned: StapelEvent = event("categories.catalog.returned", "The catalogue was opened from an unknown address")

    /** A failed or held read was started again. */
    public val LoadRetried: StapelEvent = event("categories.load.retried", "A catalogue read was started again", "screen" to "catalog, category or picker")

    /** A level of the picker was opened. */
    public val PickerLevelOpened: StapelEvent = event("categories.picker.level.opened", "A level of the category picker was opened", "depth" to "How deep, the top being 0")

    /** A category was picked. */
    public val CategoryPicked: StapelEvent = event("categories.picker.picked", "A category was picked in the picker")
}
