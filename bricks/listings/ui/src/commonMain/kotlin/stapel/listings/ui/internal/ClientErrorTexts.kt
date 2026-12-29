package stapel.listings.ui.internal

import stapel.listings.favourite.Favourites
import stapel.result.ErrorCode
import stapel.result.text.ErrorCatalog
import stapel.result.text.ErrorSpec
import stapel.result.text.LocaleTag

/** English and Russian texts of the codes this library makes up itself, which no contract has. */
internal object ClientErrorTexts : ErrorCatalog {
    override val owner: String = "listings"

    override fun spec(code: ErrorCode): ErrorSpec? = null

    override fun template(code: ErrorCode, locale: LocaleTag): String? = when (code.value) {
        Favourites.ACCOUNT_CHANGED -> ACCOUNT_CHANGED[locale.value]
        Favourites.SESSION_UNDETERMINED -> SESSION_UNDETERMINED[locale.value]
        else -> null
    }

    private val ACCOUNT_CHANGED = mapOf(
        "en" to "The account changed before this was saved. Try again.",
        "ru" to "Аккаунт сменился раньше, чем это сохранилось. Попробуйте ещё раз.",
    )

    private val SESSION_UNDETERMINED = mapOf(
        "en" to "We were still checking who is signed in, so this was not saved. Try again.",
        "ru" to "Мы ещё проверяли, кто вошёл, поэтому это не сохранилось. Попробуйте ещё раз.",
    )
}
