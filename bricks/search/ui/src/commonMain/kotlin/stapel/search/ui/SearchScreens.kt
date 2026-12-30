package stapel.search.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.image.StapelImage
import stapel.search.model.SearchHit
import stapel.search.place.SearchPlaces
import stapel.search.presentation.FilterDraftIntent
import stapel.search.presentation.FilterDraftState
import stapel.search.presentation.SearchIntent
import stapel.search.presentation.SearchState
import stapel.search.ui.internal.LocalBrickMeasure
import stapel.ui.PaneMeasure

/**
 * Draws one result: the host's own card. The result carries the stored fields exactly as the server sent
 * them ([SearchHit.card]). A paid placement ([SearchHit.promoted]) has to be marked: the law asks for it.
 */
public fun interface SearchCardSlot {
    /**
     * Draws [hit] as wide as its grid cell.
     *
     * @param onOpen opens the result; null when the host opens none.
     */
    @Composable
    public fun Card(hit: SearchHit, onOpen: (() -> Unit)?)

    /** Defaults. */
    public companion object {
        /** [SearchCard]. */
        public val Default: SearchCardSlot = SearchCardSlot { hit, onOpen -> SearchCard(hit, onOpen) }
    }
}

/**
 * Turns a picture reference of a result into a picture, for [SearchCard]. The reference is opaque: what it
 * means is the deployment's media layout. The default draws addresses and drops every other reference.
 */
public fun interface SearchImages {
    /** The picture of [reference], or null to draw the card without one. */
    public fun image(reference: String): StapelImage?

    /** Defaults. */
    public companion object {
        /** Draws `http(s)://` and host-relative addresses only. */
        public val Addresses: SearchImages = SearchImages { reference ->
            reference.takeIf { it.startsWith("https://") || it.startsWith("http://") || it.startsWith("/") }?.let { StapelImage.link(it) }
        }
    }
}

/** The result pictures of the subtree ([SearchImages.Addresses] unless a host provides its own). */
public val LocalSearchImages: ProvidableCompositionLocal<SearchImages> = staticCompositionLocalOf { SearchImages.Addresses }

/**
 * Names a category for the chip that takes it off. An answer names a category by its address only; an app with a
 * catalogue knows the name a person reads.
 */
public fun interface SearchCategoryNames {
    /**
     * The name of the category at [path], null when it is not known (yet).
     *
     * @param path the ids from the root to it joined with `/`; before the first answer, the category as the search has it.
     */
    @Composable
    public fun name(path: String): String?

    /** Defaults. */
    public companion object {
        /** Knows no names: the chip shows the category's address. */
        public val None: SearchCategoryNames = SearchCategoryNames { null }
    }
}

/** The category names of the subtree ([SearchCategoryNames.None] unless a host provides its own). */
public val LocalSearchCategoryNames: ProvidableCompositionLocal<SearchCategoryNames> = staticCompositionLocalOf { SearchCategoryNames.None }

/**
 * The places of the subtree: what a searched point is called and where a person may choose one. Null (the default) offers
 * none, and the chip of a place that came with a link says how far around it the search goes.
 */
public val LocalSearchPlaces: ProvidableCompositionLocal<SearchPlaces?> = staticCompositionLocalOf { null }

/**
 * The screen table: every search screen as a stateless composable of its presenters' states and callbacks.
 * A project replaces one by delegation: `object MyScreens : SearchScreens by DefaultSearchScreens { … }`.
 */
@Stable
public interface SearchScreens {
    /**
     * The search page: the field with its suggestions over the results.
     *
     * @param draft the filters being edited; its sheet is on screen while it is open.
     * @param onOpen opens a result; null when the host opens none.
     */
    @Composable
    public fun Results(
        state: SearchState,
        draft: FilterDraftState,
        onIntent: (SearchIntent) -> Unit,
        onDraft: (FilterDraftIntent) -> Unit,
        onOpen: ((SearchHit) -> Unit)?,
        card: SearchCardSlot,
    )

    /**
     * The results alone, filters and order included, for a host's page (a category's feed). It scrolls itself. Its
     * category is the page's own and not a filter to take off.
     */
    @Composable
    public fun Feed(
        state: SearchState,
        draft: FilterDraftState,
        onIntent: (SearchIntent) -> Unit,
        onDraft: (FilterDraftIntent) -> Unit,
        onOpen: ((SearchHit) -> Unit)?,
        card: SearchCardSlot,
    )
}

/** This library's screens. */
public object DefaultSearchScreens : SearchScreens {
    /** [SearchScreen], as wide as [LocalSearchMeasure] or `di.SearchBrick` lets it grow. */
    @Composable
    override fun Results(
        state: SearchState,
        draft: FilterDraftState,
        onIntent: (SearchIntent) -> Unit,
        onDraft: (FilterDraftIntent) -> Unit,
        onOpen: ((SearchHit) -> Unit)?,
        card: SearchCardSlot,
    ) {
        SearchScreen(state, draft, onIntent, onDraft, onOpen, card, measure = LocalSearchMeasure.current ?: LocalBrickMeasure.current)
    }

    /** [SearchResults]. */
    @Composable
    override fun Feed(
        state: SearchState,
        draft: FilterDraftState,
        onIntent: (SearchIntent) -> Unit,
        onDraft: (FilterDraftIntent) -> Unit,
        onOpen: ((SearchHit) -> Unit)?,
        card: SearchCardSlot,
    ) {
        SearchResults(state, draft, onIntent, onDraft, onOpen, card, categoryFixed = true)
    }
}

/** The screen table the bindings draw through; [DefaultSearchScreens] unless a project provides its own. */
public val LocalSearchScreens: ProvidableCompositionLocal<SearchScreens> = staticCompositionLocalOf { DefaultSearchScreens }

/**
 * How wide the default search page of a subtree may grow; null (the default) leaves it to what `di.SearchBrick` was
 * given, [PaneMeasure.Wide] without the brick. A [SearchFeed] is as wide as its page.
 */
public val LocalSearchMeasure: ProvidableCompositionLocal<PaneMeasure?> = staticCompositionLocalOf { null }

/** Stable test tags of the default screens. */
public object SearchTestTags {
    /** The search page root. */
    public const val PAGE: String = "search.results"

    /** The search field. */
    public const val FIELD: String = "search.box"

    /** The button that looks like the field and opens the page to type on. */
    public const val FIELD_BUTTON: String = "search.field.open"

    /** The page to type a search on. */
    public const val START: String = "search.start"

    /** Searches for the typed text as it is. */
    public const val START_TEXT: String = "search.start.text"

    /** Searches for the typed text without what the search is narrowed by. */
    public const val START_EVERYWHERE: String = "search.start.everywhere"

    /** All the filters beside the results of a wide window. */
    public const val RAIL: String = "search.rail"

    /** The category searched in, over the results. */
    public const val SECTION: String = "search.section"

    /** The step to a category among the filters; null is all of them. */
    public fun section(category: String?): String = "search.section.${category ?: "all"}"

    /** A category with results, offered over them. */
    public fun found(category: String): String = "search.found.$category"

    /** The choice of a place. */
    public const val PLACE_SHEET: String = "search.place"

    /** The field for the name of a place. */
    public const val PLACE_FIELD: String = "search.place.field"

    /** Chooses the city the device is in. */
    public const val PLACE_HERE: String = "search.place.here"

    /** Why that city is not known. */
    public const val PLACE_TROUBLE: String = "search.place.trouble"

    /** Searches around the chosen place. */
    public const val PLACE_APPLY: String = "search.place.apply"

    /** Searches everywhere. */
    public const val PLACE_EVERYWHERE: String = "search.place.everywhere"

    /** The [index]th place found by its name. */
    public fun place(index: Int): String = "search.place.found.$index"

    /** The button of a distance of [km] kilometres. */
    public fun radius(km: String): String = "search.place.radius.$km"

    /** What the results are of. */
    public const val HEADING: String = "search.results.heading"

    /** Takes off everything the search is narrowed by. */
    public const val RESET_ALL: String = "search.results.reset"

    /** The [index]th recent search. */
    public fun recent(index: Int): String = "search.start.recent.$index"

    /** The button to one filter in the row over the results; [slug] is the feature. */
    public fun quick(slug: String): String = "search.quick.$slug"

    /** The button of a [SearchBox] that searches for what is typed. */
    public const val SUBMIT: String = "search.box.submit"

    /** The button that empties a compact field. */
    public const val CLEAR: String = "search.field.clear"

    /** The suggestions under the field. */
    public const val SUGGESTIONS: String = "search.box.suggestions"

    /** How many match. */
    public const val COUNT: String = "search.results.count"

    /** The button that opens the filters. */
    public const val FILTERS: String = "search.filters.open"

    /** The filters. */
    public const val SHEET: String = "search.filters"

    /** The button that applies the filters. */
    public const val APPLY: String = "search.filters.apply"

    /** The button that empties the draft of the filters. */
    public const val CLEAR_DRAFT: String = "search.filters.clear"

    /** The button that takes every filter off the results. */
    public const val CLEAR_ALL: String = "search.filters.clear_all"

    /** The button that opens the choice of an order. */
    public const val SORT: String = "search.sort"

    /** The choice of an order. */
    public const val SORT_SHEET: String = "search.sort.sheet"

    /** The category among the applied filters. */
    public const val CATEGORY: String = "search.filter.category"

    /** The place among the applied filters. */
    public const val PLACE: String = "search.filter.place"

    /** The grid of results. */
    public const val GRID: String = "search.grid"

    /** The row after the last result: loading, failed or the end. */
    public const val APPEND: String = "search.grid.append"

    /** The row over held results that could not be read again. */
    public const val STALE: String = "search.grid.stale"

    /** Nothing was found. */
    public const val EMPTY: String = "search.empty"

    /** A failed search. */
    public const val ERROR: String = "search.error"

    /** What the results can be narrowed by could not be read. */
    public const val FILTERS_ERROR: String = "search.filters.error"

    /** The suggested text at [index]. */
    public fun term(index: Int): String = "search.suggestion.text.$index"

    /** The suggested category [id]. */
    public fun category(id: Int): String = "search.suggestion.category.$id"

    /** The applied value [value] of the feature [slug]. */
    public fun applied(slug: String, value: String): String = "search.filter.$slug.$value"

    /** The applied range of the feature [slug]. */
    public fun appliedRange(slug: String): String = "search.filter.$slug"

    /** The choice of [value] of the feature [slug] in the filters. */
    public fun option(slug: String, value: String): String = "search.option.$slug.$value"

    /** The button that unfolds the values of [slug]. */
    public fun fold(slug: String): String = "search.option.$slug"

    /** The lower end of the range [slug] in the filters. */
    public fun from(slug: String): String = "search.range.$slug.from"

    /** The upper end of the range [slug] in the filters. */
    public fun to(slug: String): String = "search.range.$slug.to"

    /** The default card of the result [id]. */
    public fun hit(id: String): String = "search.hit.$id"
}
