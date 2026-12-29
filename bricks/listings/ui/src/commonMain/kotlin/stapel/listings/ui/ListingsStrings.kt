package stapel.listings.ui

import stapel.i18n.I18nBundle
import stapel.i18n.PluralKey
import stapel.i18n.StringKey
import stapel.listings.api.error.ListingsErrorCatalog
import stapel.listings.model.ListingStatus
import stapel.listings.ui.internal.ClientErrorTexts
import stapel.result.text.ErrorCatalog

/** Typed keys of the copy; the key names are the web pair's where it says the same. */
public object ListingsStrings {
    /** "No photo". */
    public val NoPhoto: StringKey = StringKey("listings.card.no_photo")

    /** Stands for a price nobody named. */
    public val NoPrice: StringKey = StringKey("listings.card.price_absent")

    /** "Save to favourites". */
    public val Save: StringKey = StringKey("listings.card.favorite_add")

    /** "Remove from favourites". */
    public val Unsave: StringKey = StringKey("listings.card.favorite_remove")

    /** Stands for a title nobody wrote. */
    public val Untitled: StringKey = StringKey("listings.card.untitled")

    /** Which photo of how many; takes `index` and `total`. */
    public val Counter: StringKey = StringKey("listings.card.photo_counter")

    /** "Share". */
    public val Share: StringKey = StringKey("listings.share.action")

    /** "Report". */
    public val Report: StringKey = StringKey("listings.detail.report")

    /** The listing is being read. */
    public val Loading: StringKey = StringKey("listings.detail.loading")

    /** No listing at this address. */
    public val NotFound: StringKey = StringKey("listings.detail.not_found")

    /** The listing was deleted. */
    public val Removed: StringKey = StringKey("listings.detail.removed")

    /** The listing is not on the board. */
    public val Withdrawn: StringKey = StringKey("listings.detail.withdrawn")

    /** "Description": the heading of the seller's text. */
    public val Description: StringKey = StringKey("listings.detail.description")

    /** "Details": the heading of the parameters. */
    public val Parameters: StringKey = StringKey("listings.detail.specs")

    /** The name of a photo; takes `index` and `total`. */
    public val PhotoName: StringKey = StringKey("listings.detail.photo_alt")

    /** When it was published; takes `date`. */
    public val PublishedAt: StringKey = StringKey("listings.detail.published_at")

    /** Until when it is offered; takes `date`. */
    public val ExpiresAt: StringKey = StringKey("listings.detail.expires_at")

    /** "Views": stands before their number. */
    public val Views: StringKey = StringKey("listings.detail.views")

    /** How often it was looked at, in words: "12 views". */
    public val ViewCount: PluralKey = PluralKey("listings.detail.view_count")

    /** "All details": shows the parameters that are folded. */
    public val AllParameters: StringKey = StringKey("listings.detail.specs_all")

    /** Says that the listing is the reader's own. */
    public val Mine: StringKey = StringKey("listings.detail.mine")

    /** The stock ran out. */
    public val OutOfStock: StringKey = StringKey("listings.detail.out_of_stock")

    /** Opens the photos full size. */
    public val PhotosOpen: StringKey = StringKey("listings.detail.gallery_open")

    /** "Previous photo". */
    public val PhotoPrevious: StringKey = StringKey("listings.detail.gallery_prev")

    /** "Next photo". */
    public val PhotoNext: StringKey = StringKey("listings.detail.gallery_next")

    /** "Close photos". */
    public val PhotosClose: StringKey = StringKey("listings.detail.gallery_close")

    /** "Similar listings". */
    public val Similar: StringKey = StringKey("listings.detail.similar")

    /** The answer yes, when the catalogue has no words of its own. */
    public val Yes: StringKey = StringKey("listings.detail.yes")

    /** The answer no, when the catalogue has no words of its own. */
    public val No: StringKey = StringKey("listings.detail.no")

    /** Stands for a value the seller gave and others do not see. */
    public val Withheld: StringKey = StringKey("listings.detail.withheld")

    /** "Favourites". */
    public val Favourites: StringKey = StringKey("listings.favorites.title")

    /** Nothing is saved. */
    public val FavouritesEmpty: StringKey = StringKey("listings.favorites.empty")

    /** How to save a listing. */
    public val FavouritesEmptyHint: StringKey = StringKey("listings.favorites.empty_hint")

    /** Why the favourites need an account. */
    public val FavouritesSignInHint: StringKey = StringKey("listings.favorites.sign_in_hint")

    /** "Sign in". */
    public val SignIn: StringKey = StringKey("listings.card.sign_in")

    /** "Listing": the navigation label. */
    public val NavDetail: StringKey = StringKey("listings.nav.detail")

    /** "Favourites": the navigation label. */
    public val NavFavourites: StringKey = StringKey("listings.nav.favorites")

    /** A date; takes `day`, `month` and `year`. */
    public val Date: StringKey = StringKey("listings.date.full")

    /** A date of this year; takes `day` and `month`. */
    public val DateOfYear: StringKey = StringKey("listings.date.short")

    /** "today", in the middle of a line. */
    public val Today: StringKey = StringKey("listings.date.today")

    /** "yesterday", in the middle of a line. */
    public val Yesterday: StringKey = StringKey("listings.date.yesterday")

    /** The month names as a date uses them (`listings.date.month.1` … `.12`; genitive in Russian). */
    public val Months: List<StringKey> = (1..12).map { StringKey("listings.date.month.$it") }

    /** The name of [status]; null for one this library does not know. */
    public fun status(status: ListingStatus): StringKey? =
        if (status == ListingStatus.Other) null else StringKey("listings.status.${status.name.lowercase()}")
}

private val MONTHS_EN = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
private val MONTHS_RU = listOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря")

private fun months(names: List<String>) = names.mapIndexed { i, name -> "listings.date.month.${i + 1}" to name }

private val EN: Map<String, String> = mapOf(
    "listings.status.draft" to "Draft",
    "listings.status.pending" to "Awaiting review",
    "listings.status.published" to "Published",
    "listings.status.paused" to "Paused",
    "listings.status.expired" to "Expired",
    "listings.status.sold" to "Sold",
    "listings.status.rejected" to "Rejected",
    "listings.status.blocked" to "Taken down",
    "listings.status.archived" to "Archived",
    "listings.card.no_photo" to "No photo",
    "listings.card.price_absent" to "Price not specified",
    "listings.card.favorite_add" to "Save to favourites",
    "listings.card.favorite_remove" to "Remove from favourites",
    "listings.card.untitled" to "Untitled listing",
    "listings.card.photo_counter" to "{index} of {total}",
    "listings.share.action" to "Share",
    "listings.detail.report" to "Report",
    "listings.detail.loading" to "Loading the listing…",
    "listings.detail.not_found" to "There is no listing at this address",
    "listings.detail.removed" to "This listing was removed",
    "listings.detail.withdrawn" to "This listing is no longer published",
    "listings.detail.description" to "Description",
    "listings.detail.specs" to "Details",
    "listings.detail.photo_alt" to "Photo {index} of {total}",
    "listings.detail.published_at" to "Published {date}",
    "listings.detail.expires_at" to "Listed until {date}",
    "listings.detail.views" to "Views",
    "listings.detail.view_count.one" to "{count} view",
    "listings.detail.view_count.other" to "{count} views",
    "listings.detail.specs_all" to "All details",
    "listings.detail.mine" to "This is your listing",
    "listings.detail.out_of_stock" to "Out of stock",
    "listings.detail.gallery_open" to "See all photos full size",
    "listings.detail.gallery_prev" to "Previous photo",
    "listings.detail.gallery_next" to "Next photo",
    "listings.detail.gallery_close" to "Close photos",
    "listings.detail.similar" to "Similar listings",
    "listings.detail.yes" to "Yes",
    "listings.detail.no" to "No",
    "listings.detail.withheld" to "Provided, not shown",
    "listings.favorites.title" to "Favourites",
    "listings.favorites.empty" to "You have not saved anything yet",
    "listings.favorites.empty_hint" to "Tap 'Save to favourites' on any listing and it will be waiting here.",
    "listings.favorites.sign_in_hint" to "Favourites are kept with your account, so they follow you between devices.",
    "listings.card.sign_in" to "Sign in",
    "listings.nav.detail" to "Listing",
    "listings.nav.favorites" to "Favourites",
    "listings.date.full" to "{month} {day}, {year}",
    "listings.date.short" to "{month} {day}",
    "listings.date.today" to "today",
    "listings.date.yesterday" to "yesterday",
) + months(MONTHS_EN)

private val RU: Map<String, String> = mapOf(
    "listings.status.draft" to "Черновик",
    "listings.status.pending" to "На проверке",
    "listings.status.published" to "Опубликовано",
    "listings.status.paused" to "Приостановлено",
    "listings.status.expired" to "Срок вышел",
    "listings.status.sold" to "Продано",
    "listings.status.rejected" to "Отклонено",
    "listings.status.blocked" to "Снято модератором",
    "listings.status.archived" to "В архиве",
    "listings.card.no_photo" to "Без фото",
    "listings.card.price_absent" to "Цена не указана",
    "listings.card.favorite_add" to "В избранное",
    "listings.card.favorite_remove" to "Убрать из избранного",
    "listings.card.untitled" to "Объявление без названия",
    "listings.card.photo_counter" to "{index} из {total}",
    "listings.share.action" to "Поделиться",
    "listings.detail.report" to "Пожаловаться",
    "listings.detail.loading" to "Загружаем объявление…",
    "listings.detail.not_found" to "По этому адресу объявления нет",
    "listings.detail.removed" to "Это объявление удалено",
    "listings.detail.withdrawn" to "Объявление снято с публикации",
    "listings.detail.description" to "Описание",
    "listings.detail.specs" to "Характеристики",
    "listings.detail.photo_alt" to "Фото {index} из {total}",
    "listings.detail.published_at" to "Опубликовано {date}",
    "listings.detail.expires_at" to "В продаже до {date}",
    "listings.detail.views" to "Просмотры",
    "listings.detail.view_count.one" to "{count} просмотр",
    "listings.detail.view_count.few" to "{count} просмотра",
    "listings.detail.view_count.many" to "{count} просмотров",
    "listings.detail.view_count.other" to "{count} просмотра",
    "listings.detail.specs_all" to "Все характеристики",
    "listings.detail.mine" to "Это ваше объявление",
    "listings.detail.out_of_stock" to "Нет в наличии",
    "listings.detail.gallery_open" to "Посмотреть все фото крупно",
    "listings.detail.gallery_prev" to "Предыдущее фото",
    "listings.detail.gallery_next" to "Следующее фото",
    "listings.detail.gallery_close" to "Закрыть фото",
    "listings.detail.similar" to "Похожие объявления",
    "listings.detail.yes" to "Да",
    "listings.detail.no" to "Нет",
    "listings.detail.withheld" to "Указано, не показывается",
    "listings.favorites.title" to "Избранное",
    "listings.favorites.empty" to "Вы ещё ничего не сохранили",
    "listings.favorites.empty_hint" to "Нажмите «В избранное» в любом объявлении — оно будет ждать здесь.",
    "listings.favorites.sign_in_hint" to "Избранное хранится в аккаунте, поэтому переходит с вами на другие устройства.",
    "listings.card.sign_in" to "Войти",
    "listings.nav.detail" to "Объявление",
    "listings.nav.favorites" to "Избранное",
    "listings.date.full" to "{day} {month} {year}",
    "listings.date.short" to "{day} {month}",
    "listings.date.today" to "сегодня",
    "listings.date.yesterday" to "вчера",
) + months(MONTHS_RU)

/** This library's copy in English and Russian. */
public val ListingsUiBundle: I18nBundle = I18nBundle(namespace = "listings", locales = mapOf("en" to { EN }, "ru" to { RU }))

/** The error catalogs of this library: the contract's English texts, the Russian ones ([ListingsErrorTextsRu]) and both for its own codes. */
public fun listingsErrorCatalogs(): List<ErrorCatalog> = listOf(ListingsErrorCatalog, ListingsErrorTextsRu, ClientErrorTexts)
