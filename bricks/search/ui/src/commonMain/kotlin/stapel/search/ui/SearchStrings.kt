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

    /** The heading of the results of everything there is. */
    public val Everything: StringKey = StringKey("search.results.everything")

    /** Takes off everything the search is narrowed by. */
    public val ResetAll: StringKey = StringKey("search.results.reset_all")

    /** What was searched for lately. */
    public val Recent: StringKey = StringKey("search.start.recent")

    /** Forgets the recent searches. */
    public val RecentClear: StringKey = StringKey("search.start.recent_clear")

    /** Searches for the typed text; takes `text`. */
    public val LookFor: StringKey = StringKey("search.start.text")

    /** Searches for the typed text in the category the search is in; takes `text` and `category`. */
    public val LookForIn: StringKey = StringKey("search.start.text_in")

    /** Searches for the typed text without what the search is narrowed by; takes `text`. */
    public val LookEverywhere: StringKey = StringKey("search.start.text_everywhere")

    /** What to do when what narrows the search leaves nothing. */
    public val Loosen: StringKey = StringKey("search.empty.loosen")

    /** What stands between the whole and the parts of a number. */
    public val DecimalPoint: StringKey = StringKey("search.decimal_point")

    /** The filter that is the category. */
    public val Section: StringKey = StringKey("search.section")

    /** The step out of every category. */
    public val AllSections: StringKey = StringKey("search.section.all")

    /** A category with how many of the results it holds; takes `name` and `count`. */
    public val SectionFound: StringKey = StringKey("search.section.found")

    /** What a row of categories with results is, for a screen reader. */
    public val SectionsFound: StringKey = StringKey("search.section.where")

    /** The button of filters that leave nothing. */
    public val ShowNone: StringKey = StringKey("search.filters.show_none")

    /** Nothing was found around a place; takes `place`. */
    public val NothingAround: StringKey = StringKey("search.empty.around")

    /** What to do when a text alone finds nothing. */
    public val Typo: StringKey = StringKey("search.empty.typo")

    /** Searches without the text. */
    public val ClearText: StringKey = StringKey("search.empty.clear_text")

    /** A place with the distance around it; takes `place` and `km`. */
    public val PlaceAround: StringKey = StringKey("search.geo.around")

    /** The title of the choice of a place. */
    public val PlaceTitle: StringKey = StringKey("search.place.title")

    /** Closes the choice of a place. */
    public val PlaceClose: StringKey = StringKey("search.place.dismiss")

    /** The field for the name of a place. */
    public val PlaceField: StringKey = StringKey("search.place.field")

    /** No place: the search goes everywhere. */
    public val PlaceEverywhere: StringKey = StringKey("search.geo.clear")

    /** Searches around the chosen place. */
    public val PlaceApply: StringKey = StringKey("search.place.apply")

    /** Takes the chosen place for the search about to be typed. */
    public val PlaceChoose: StringKey = StringKey("search.place.choose")

    /** Chooses the city the device is in. */
    public val PlaceHere: StringKey = StringKey("search.place.here")

    /** While the device is asked where it is. */
    public val PlaceLocating: StringKey = StringKey("search.place.locating")

    /** The device may not say where it is. */
    public val PlaceDenied: StringKey = StringKey("search.place.denied")

    /** The device's location is off. */
    public val PlaceSwitchedOff: StringKey = StringKey("search.place.switched_off")

    /** The device did not answer in time. */
    public val PlaceTimedOut: StringKey = StringKey("search.place.timed_out")

    /** No city is known where the device is. */
    public val PlaceNoCity: StringKey = StringKey("search.place.no_city")

    /** No place is called so. */
    public val PlaceNothing: StringKey = StringKey("search.place.nothing")

    /** How far around the place to search. */
    public val PlaceRadius: StringKey = StringKey("search.place.radius")

    /** A distance; takes `km`. */
    public val PlaceKm: StringKey = StringKey("search.geo.radius_km_short")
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
    "search.results.everything" to "All listings",
    "search.results.reset_all" to "Reset all",
    "search.start.recent" to "Recent searches",
    "search.start.recent_clear" to "Clear",
    "search.start.text" to "Search for “{text}”",
    "search.start.text_in" to "Search for “{text}” in {category}",
    "search.start.text_everywhere" to "Search for “{text}” everywhere",
    "search.empty.loosen" to "Take off one of these:",
    "search.decimal_point" to ".",
    "search.section" to "Section",
    "search.section.all" to "All sections",
    "search.section.found" to "{name} {count}",
    "search.section.where" to "Found in",
    "search.filters.show_none" to "Nothing found",
    "search.empty.around" to "Nothing around here: {place}",
    "search.empty.typo" to "Check the spelling or use fewer words",
    "search.empty.clear_text" to "Clear the text",
    "search.geo.around" to "{place}, {km} km around",
    "search.place.title" to "Where to search",
    "search.place.dismiss" to "Close the choice of a place",
    "search.place.field" to "City or district",
    "search.geo.clear" to "Anywhere",
    "search.place.apply" to "Search here",
    "search.place.choose" to "Choose this place",
    "search.place.here" to "My location",
    "search.place.locating" to "Finding your city…",
    "search.place.denied" to "The app may not use your location. Allow it in the settings or type a city above.",
    "search.place.switched_off" to "Location is switched off on this device. Switch it on or type a city above.",
    "search.place.timed_out" to "The device took too long to answer. Try again or type a city above.",
    "search.place.no_city" to "No city was found near you. Type it above.",
    "search.place.nothing" to "No such place. Check the name.",
    "search.place.radius" to "Distance around",
    "search.geo.radius_km_short" to "{km} km",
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
    "search.results.everything" to "Все объявления",
    "search.results.reset_all" to "Сбросить всё",
    "search.start.recent" to "Недавние запросы",
    "search.start.recent_clear" to "Очистить",
    "search.start.text" to "Искать «{text}»",
    "search.start.text_in" to "Искать «{text}» в разделе «{category}»",
    "search.start.text_everywhere" to "Искать «{text}» везде",
    "search.empty.loosen" to "Уберите одно из условий:",
    "search.decimal_point" to ",",
    "search.section" to "Раздел",
    "search.section.all" to "Все разделы",
    "search.section.found" to "{name} {count}",
    "search.section.where" to "Найдено в разделах",
    "search.filters.show_none" to "Ничего не найдено",
    "search.empty.around" to "Рядом ничего нет: {place}",
    "search.empty.typo" to "Проверьте, нет ли опечатки, или сократите запрос",
    "search.empty.clear_text" to "Очистить запрос",
    "search.geo.around" to "{place}, {km} км",
    "search.place.title" to "Где искать",
    "search.place.dismiss" to "Закрыть выбор места",
    "search.place.field" to "Город или район",
    "search.geo.clear" to "Везде",
    "search.place.apply" to "Искать здесь",
    "search.place.choose" to "Выбрать место",
    "search.place.here" to "Моё местоположение",
    "search.place.locating" to "Определяем город…",
    "search.place.denied" to "Доступ к геопозиции запрещён. Разрешите его в настройках или впишите город выше.",
    "search.place.switched_off" to "Геопозиция на устройстве выключена. Включите её или впишите город выше.",
    "search.place.timed_out" to "Устройство не ответило вовремя. Попробуйте ещё раз или впишите город выше.",
    "search.place.no_city" to "Не удалось узнать ваш город. Впишите его выше.",
    "search.place.nothing" to "Такого места не нашлось. Проверьте название.",
    "search.place.radius" to "В радиусе",
    "search.geo.radius_km_short" to "{km} км",
)

/** This library's copy in English and Russian. */
public val SearchUiBundle: I18nBundle = I18nBundle(namespace = "search", locales = mapOf("en" to { EN }, "ru" to { RU }))

/** The error catalogs of this library: the contract's English texts. */
public fun searchErrorCatalogs(): List<ErrorCatalog> = listOf(SearchErrorCatalog)
