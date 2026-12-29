package stapel.categories.ui

import stapel.categories.api.error.CategoriesErrorCatalog
import stapel.i18n.I18nBundle
import stapel.i18n.StringKey
import stapel.result.text.ErrorCatalog

/** Typed keys of the copy shared with the web pair (same key names). */
public object CategoriesStrings {
    /** "Catalogue": the title of the top level. */
    public val CatalogTitle: StringKey = StringKey("categories.catalog.title")

    /** "This catalogue has no categories yet". */
    public val CatalogEmpty: StringKey = StringKey("categories.catalog.empty")

    /** "Category": the navigation label of a category page. */
    public val CategoryTitle: StringKey = StringKey("categories.category.title")

    /** "There is no category at this address". */
    public val UnknownSlug: StringKey = StringKey("categories.category.unknown_slug")

    /** Why an address may be unknown. */
    public val UnknownSlugHint: StringKey = StringKey("categories.category.unknown_slug_hint")

    /** "Back to the catalogue". */
    public val BackToCatalog: StringKey = StringKey("categories.category.back_to_catalog")

    /** "This category has no subcategories". */
    public val NoSubcategories: StringKey = StringKey("categories.category.no_subcategories")

    /** "All": the first choice of a filter over a category's values. */
    public val All: StringKey = StringKey("categories.tiles.all")

    /** Names the category a picker holds; takes `name`. */
    public val PickerChosen: StringKey = StringKey("categories.picker.chosen")
}

private val EN: Map<String, String> = mapOf(
    "categories.catalog.title" to "Catalogue",
    "categories.catalog.empty" to "This catalogue has no categories yet",
    "categories.category.title" to "Category",
    "categories.category.unknown_slug" to "There is no category at this address",
    "categories.category.unknown_slug_hint" to "The address may be out of date.",
    "categories.category.back_to_catalog" to "Back to the catalogue",
    "categories.category.no_subcategories" to "This category has no subcategories",
    "categories.tiles.all" to "All",
    "categories.picker.chosen" to "Chosen: {name}",
)

private val RU: Map<String, String> = mapOf(
    "categories.catalog.title" to "Каталог",
    "categories.catalog.empty" to "В каталоге пока нет категорий.",
    "categories.category.title" to "Категория",
    "categories.category.unknown_slug" to "По этому адресу нет категории.",
    "categories.category.unknown_slug_hint" to "Возможно, адрес устарел.",
    "categories.category.back_to_catalog" to "Вернуться в каталог",
    "categories.category.no_subcategories" to "У этой категории нет подкатегорий.",
    "categories.tiles.all" to "Все",
    "categories.picker.chosen" to "Выбрано: {name}",
)

/** This library's copy in English and Russian. */
public val CategoriesUiBundle: I18nBundle = I18nBundle(namespace = "categories", locales = mapOf("en" to { EN }, "ru" to { RU }))

/** The error catalogs of this library: the contract's English texts. */
public fun categoriesErrorCatalogs(): List<ErrorCatalog> = listOf(CategoriesErrorCatalog)
