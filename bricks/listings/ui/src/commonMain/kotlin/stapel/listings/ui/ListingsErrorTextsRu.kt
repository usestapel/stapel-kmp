package stapel.listings.ui

import stapel.result.ErrorCode
import stapel.result.text.ErrorCatalog
import stapel.result.text.ErrorSpec
import stapel.result.text.LocaleTag

/**
 * Russian texts of the error codes a buyer can meet; the seller's operations have none here. Register after the
 * app's own catalogs: see [listingsErrorCatalogs].
 */
public object ListingsErrorTextsRu : ErrorCatalog {
    /** `listings`: the brick these texts belong to. */
    override val owner: String = "listings"

    /** Every code this catalog translates. */
    public val codes: Set<String> get() = TEXTS.keys

    /** Always null: the contract entries come from the domain's `ListingsErrorCatalog`. */
    override fun spec(code: ErrorCode): ErrorSpec? = null

    /** The Russian template for [code], only for the `ru` tag (the resolver walks `ru-RU` → `ru` → `en`). */
    override fun template(code: ErrorCode, locale: LocaleTag): String? = if (locale.value == "ru") TEXTS[code.value] else null

    private val TEXTS: Map<String, String> = mapOf(
        "error.400.bad_request" to "Некорректный запрос",
        "error.400.too_many_ids" to "Слишком много идентификаторов: запрошено {requested}, максимум {limit} за один запрос",
        "error.400.validation_error" to "Ошибка валидации",
        "error.401.unauthorized" to "Требуется аутентификация",
        "error.403.forbidden" to "У вас нет прав для выполнения этого действия",
        "error.403.network_blocked" to "Запросы из этой сети не разрешены.",
        "error.404.ad_not_found" to "Объявление не найдено",
        "error.404.listing_not_found" to "Объявление не найдено",
        "error.404.not_found" to "Запрошенный ресурс не найден",
        "error.408.request_timeout" to "Время ожидания запроса истекло",
        "error.409.already_favorited" to "Объявление уже в избранном",
        "error.409.conflict" to "Ресурс уже существует",
        "error.429.rate_limit" to
            "Слишком много попыток. Повторите попытку через {retry_after_display} ({retry_after} с, около {retry_after_minutes} мин).",
        "error.429.too_many_requests" to "Слишком много запросов. Пожалуйста, повторите попытку позже.",
        "error.500.internal" to "Что-то пошло не так",
    )
}
