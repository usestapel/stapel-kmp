package stapel.search.ui

import stapel.i18n.I18nBundle
import stapel.i18n.PluralKey
import stapel.i18n.StringKey
import stapel.result.text.ErrorCatalog
import stapel.search.api.error.SearchErrorCatalog

/** Typed keys of the copy shared with the web pair (same key names). */
public object SearchStrings {
    /** "Search": the title and the navigation label. */
    public val Title: StringKey = StringKey("search.nav.results")

    /** "Search": the name of the field. */
    public val Field: StringKey = StringKey("search.box.label")

    /** "What are you looking for?". */
    public val Placeholder: StringKey = StringKey("search.box.placeholder")

    /** Searches for what is typed. */
    public val Submit: StringKey = StringKey("search.box.submit")

    /** "Suggestions": the texts offered under the field. */
    public val Suggestions: StringKey = StringKey("search.box.suggestions")

    /** "Sections": the categories offered under the field. */
    public val Sections: StringKey = StringKey("search.box.categories")

    /** How many listings a suggested category has. */
    public val SectionCount: PluralKey = PluralKey("search.box.category_count")

    /** "Nothing matches this search". */
    public val Empty: StringKey = StringKey("search.results.empty")

    /** How many match. */
    public val CountExact: PluralKey = PluralKey("search.results.count_exact")

    /** At least how many match. */
    public val CountAtLeast: PluralKey = PluralKey("search.results.count_at_least")

    /** Why there are no further pages although more documents match. */
    public val WindowExceeded: StringKey = StringKey("search.results.window_exceeded")

    /** "Promoted": the mark of a paid placement. */
    public val Promoted: StringKey = StringKey("search.results.promoted")

    /** How far a result is; takes `km`. */
    public val Distance: StringKey = StringKey("search.results.distance_km")

    /** "Untitled": a result without a title. */
    public val Untitled: StringKey = StringKey("search.results.untitled")

    /** "Sort". */
    public val Sort: StringKey = StringKey("search.sort.label")

    /** "Most relevant". */
    public val SortRelevance: StringKey = StringKey("search.sort.relevance")

    /** "Newest first". */
    public val SortNewest: StringKey = StringKey("search.sort.newest")

    /** "Price: low to high". */
    public val SortPriceAsc: StringKey = StringKey("search.sort.price_asc")

    /** "Price: high to low". */
    public val SortPriceDesc: StringKey = StringKey("search.sort.price_desc")

    /** "Nearest first". */
    public val SortDistance: StringKey = StringKey("search.sort.distance")

    /** "Filters". */
    public val Filters: StringKey = StringKey("search.filters.short")

    /** "Filters" with how many are set; takes `count`. */
    public val FiltersCounted: StringKey = StringKey("search.filters.open")

    /** "Applied filters": the name of the chip row. */
    public val FiltersApplied: StringKey = StringKey("search.filters.applied_label")

    /** "Close the filters". */
    public val FiltersClose: StringKey = StringKey("search.filters.dismiss")

    /** "Show results": the button of the filters while their number is not known. */
    public val Show: StringKey = StringKey("search.filters.apply")

    /** "Show N results". */
    public val ShowExact: PluralKey = PluralKey("search.filters.show_count")

    /** "Show N+ results". */
    public val ShowAtLeast: PluralKey = PluralKey("search.filters.show_count_at_least")

    /** A filter with its value; takes `name` and `value`. */
    public val FilterPair: StringKey = StringKey("search.filters.chip_pair")

    /** The name of the button that takes a filter off; takes `filter`. */
    public val FilterRemove: StringKey = StringKey("search.filters.chip_remove")

    /** A range; takes `from` and `to`. */
    public val RangeBetween: StringKey = StringKey("search.filters.chip_range_between")

    /** A range without an upper end; takes `from`. */
    public val RangeFrom: StringKey = StringKey("search.filters.chip_range_from")

    /** A range without a lower end; takes `to`. */
    public val RangeTo: StringKey = StringKey("search.filters.chip_range_to")

    /** "This search offers no filters". */
    public val NoFilters: StringKey = StringKey("search.facets.empty")

    /** "Clear": empties the draft of the filters. */
    public val Clear: StringKey = StringKey("search.facets.clear")

    /** Takes every filter off; takes `count`. */
    public val ClearAll: StringKey = StringKey("search.facets.clear_all")

    /** "From". */
    public val From: StringKey = StringKey("search.facets.range_from")

    /** "To". */
    public val To: StringKey = StringKey("search.facets.range_to")

    /** What the numbers of the results lie between; takes `min` and `max`. */
    public val Bounds: StringKey = StringKey("search.facets.range_bounds")

    /** Unfolds a long list of values; takes `count`. */
    public val ShowAll: StringKey = StringKey("search.facets.show_all")

    /** Folds it again. */
    public val ShowLess: StringKey = StringKey("search.facets.show_less")

    /** Why a filter waits for another; takes `parent`. */
    public val ParentFirst: StringKey = StringKey("search.facets.parent_first")

    /** Says that the counts are approximate. */
    public val Approximate: StringKey = StringKey("search.facets.approximate")

    /** "Try widening the search". */
    public val Widen: StringKey = StringKey("search.empty.exits_title")

    /** "Search anywhere": gives up the place. */
    public val Anywhere: StringKey = StringKey("search.empty.anywhere")

    /** The place as a distance; takes `km`. */
    public val Radius: StringKey = StringKey("search.geo.radius_km")

    /** What the category of a search is called. */
    public val Category: StringKey = StringKey("search.category.title")

    /** The place when only its position is known. */
    public val Place: StringKey = StringKey("search.geo.chosen_place")
}

private val EN: Map<String, String> = mapOf(
    "search.nav.results" to "Search",
    "search.box.label" to "Search",
    "search.box.placeholder" to "What are you looking for?",
    "search.box.submit" to "Search",
    "search.box.suggestions" to "Suggestions",
    "search.box.categories" to "Sections",
    "search.box.category_count.one" to "{count} listing",
    "search.box.category_count.other" to "{count} listings",
    "search.results.empty" to "Nothing matches this search",
    "search.results.count_exact.one" to "{count} result",
    "search.results.count_exact.other" to "{count} results",
    "search.results.count_at_least.one" to "{count}+ result",
    "search.results.count_at_least.other" to "{count}+ results",
    "search.results.window_exceeded" to "This page is deeper than the search can go. Narrow the search instead of paging further.",
    "search.results.promoted" to "Promoted",
    "search.results.distance_km" to "{km} km away",
    "search.results.untitled" to "Untitled",
    "search.sort.label" to "Sort",
    "search.sort.relevance" to "Most relevant",
    "search.sort.newest" to "Newest first",
    "search.sort.price_asc" to "Price: low to high",
    "search.sort.price_desc" to "Price: high to low",
    "search.sort.distance" to "Nearest first",
    "search.filters.short" to "Filters",
    "search.filters.open" to "Filters ({count})",
    "search.filters.applied_label" to "Applied filters",
    "search.filters.dismiss" to "Close the filters",
    "search.filters.apply" to "Show results",
    "search.filters.show_count.one" to "Show {count} result",
    "search.filters.show_count.other" to "Show {count} results",
    "search.filters.show_count_at_least.one" to "Show {count}+ result",
    "search.filters.show_count_at_least.other" to "Show {count}+ results",
    "search.filters.chip_pair" to "{name}: {value}",
    "search.filters.chip_remove" to "Remove filter {filter}",
    "search.filters.chip_range_between" to "from {from} to {to}",
    "search.filters.chip_range_from" to "from {from}",
    "search.filters.chip_range_to" to "up to {to}",
    "search.facets.empty" to "This search offers no filters",
    "search.facets.clear" to "Clear",
    "search.facets.clear_all" to "Clear all filters ({count})",
    "search.facets.range_from" to "From",
    "search.facets.range_to" to "To",
    "search.facets.range_bounds" to "from {min} to {max}",
    "search.facets.show_all" to "Show all ({count})",
    "search.facets.show_less" to "Show fewer",
    "search.facets.parent_first" to "Choose {parent} first",
    "search.facets.approximate" to "Counts are approximate — there were too many candidates to count them all.",
    "search.empty.exits_title" to "Try widening the search",
    "search.empty.anywhere" to "Search anywhere",
    "search.geo.radius_km" to "Within {km} km",
    "search.category.title" to "Category",
    "search.geo.chosen_place" to "A chosen place on the map",
    "search.range.price" to "Price",
)

private val RU: Map<String, String> = mapOf(
    "search.nav.results" to "Поиск",
    "search.box.label" to "Поиск",
    "search.box.placeholder" to "Что ищете?",
    "search.box.submit" to "Найти",
    "search.box.suggestions" to "Подсказки",
    "search.box.categories" to "Разделы",
    "search.box.category_count.one" to "{count} объявление",
    "search.box.category_count.few" to "{count} объявления",
    "search.box.category_count.many" to "{count} объявлений",
    "search.box.category_count.other" to "{count} объявления",
    "search.results.empty" to "По этому запросу ничего не нашлось.",
    "search.results.count_exact.one" to "{count} объявление",
    "search.results.count_exact.few" to "{count} объявления",
    "search.results.count_exact.many" to "{count} объявлений",
    "search.results.count_exact.other" to "{count} объявления",
    "search.results.count_at_least.one" to "{count}+ объявление",
    "search.results.count_at_least.few" to "{count}+ объявления",
    "search.results.count_at_least.many" to "{count}+ объявлений",
    "search.results.count_at_least.other" to "{count}+ объявления",
    "search.results.window_exceeded" to "Эта страница глубже, чем поиск умеет выдавать. Уточните запрос вместо перелистывания.",
    "search.results.promoted" to "Продвигается",
    "search.results.distance_km" to "{km} км от вас",
    "search.results.untitled" to "Без названия",
    "search.sort.label" to "Сортировка",
    "search.sort.relevance" to "По релевантности",
    "search.sort.newest" to "Сначала новые",
    "search.sort.price_asc" to "Сначала дешевле",
    "search.sort.price_desc" to "Сначала дороже",
    "search.sort.distance" to "Сначала ближние",
    "search.filters.short" to "Фильтры",
    "search.filters.open" to "Фильтры ({count})",
    "search.filters.applied_label" to "Выбранные фильтры",
    "search.filters.dismiss" to "Закрыть фильтры",
    "search.filters.apply" to "Показать результаты",
    "search.filters.show_count.one" to "Показать {count} объявление",
    "search.filters.show_count.few" to "Показать {count} объявления",
    "search.filters.show_count.many" to "Показать {count} объявлений",
    "search.filters.show_count.other" to "Показать {count} объявления",
    "search.filters.show_count_at_least.one" to "Показать {count}+ объявление",
    "search.filters.show_count_at_least.few" to "Показать {count}+ объявления",
    "search.filters.show_count_at_least.many" to "Показать {count}+ объявлений",
    "search.filters.show_count_at_least.other" to "Показать {count}+ объявления",
    "search.filters.chip_pair" to "{name}: {value}",
    "search.filters.chip_remove" to "Убрать фильтр «{filter}»",
    "search.filters.chip_range_between" to "от {from} до {to}",
    "search.filters.chip_range_from" to "от {from}",
    "search.filters.chip_range_to" to "до {to}",
    "search.facets.empty" to "Для этого поиска фильтров нет.",
    "search.facets.clear" to "Сбросить",
    "search.facets.clear_all" to "Сбросить все фильтры ({count})",
    "search.facets.range_from" to "От",
    "search.facets.range_to" to "До",
    "search.facets.range_bounds" to "от {min} до {max}",
    "search.facets.show_all" to "Показать все ({count})",
    "search.facets.show_less" to "Свернуть",
    "search.facets.parent_first" to "Сначала выберите: {parent}",
    "search.facets.approximate" to "Счётчики приблизительные — подходящих объявлений слишком много, чтобы пересчитать все.",
    "search.empty.exits_title" to "Попробуйте расширить поиск",
    "search.empty.anywhere" to "Искать везде",
    "search.geo.radius_km" to "В радиусе {km} км",
    "search.category.title" to "Категория",
    "search.geo.chosen_place" to "Выбранное место на карте",
    "search.range.price" to "Цена",
)

/** This library's copy in English and Russian. */
public val SearchUiBundle: I18nBundle = I18nBundle(namespace = "search", locales = mapOf("en" to { EN }, "ru" to { RU }))

/** The error catalogs of this library: the contract's English texts. */
public fun searchErrorCatalogs(): List<ErrorCatalog> = listOf(SearchErrorCatalog)
