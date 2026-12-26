package stapel.gdpr.ui

import stapel.gdpr.api.error.GdprErrorCatalog
import stapel.i18n.I18nBundle
import stapel.i18n.StringKey
import stapel.result.text.ErrorCatalog

/**
 * Typed keys of this library's copy; the names are the web pair's, `gdpr.ui.*` is this library's own. The texts say
 * "requested", "closes on" and "cancelled", never that an account or its data is gone.
 */
public object GdprStrings {
    /** "Privacy": the title of the page. */
    public val Privacy: StringKey = StringKey("gdpr.privacy.heading")

    /** "Close your account". */
    public val CloseHeading: StringKey = StringKey("gdpr.closure.heading")

    /** What closing does. */
    public val CloseExplain: StringKey = StringKey("gdpr.closure.explain")

    /** "Close account": opens the question. */
    public val CloseInitiate: StringKey = StringKey("gdpr.closure.initiate")

    /** The title of the question. */
    public val ConfirmTitle: StringKey = StringKey("gdpr.closure.confirm_title")

    /** The question. */
    public val ConfirmBody: StringKey = StringKey("gdpr.closure.confirm_body")

    /** Cancelling works only until the app or the page is closed. */
    public val ConfirmWhileOpen: StringKey = StringKey("gdpr.ui.confirm.while_open")

    /** "I understand…": ticked before the closing can be confirmed. */
    public val ConfirmUnderstood: StringKey = StringKey("gdpr.ui.confirm.understood")

    /** Why it cannot be confirmed yet. */
    public val ConfirmUnderstoodFirst: StringKey = StringKey("gdpr.ui.confirm.understood_first")

    /** "Close account": confirms. */
    public val ConfirmOk: StringKey = StringKey("gdpr.closure.confirm_ok")

    /** "Keep account". */
    public val ConfirmCancel: StringKey = StringKey("gdpr.closure.confirm_cancel")

    /** The host confirms that it is them. */
    public val Confirming: StringKey = StringKey("gdpr.ui.confirming")

    /** The closing is on its way. */
    public val Closing: StringKey = StringKey("gdpr.ui.closing")

    /** "Closure requested". */
    public val Requested: StringKey = StringKey("gdpr.ui.requested")

    /** "Your account closes on {date}." */
    public val ClosesOn: StringKey = StringKey("gdpr.closure.scheduled")

    /** The same without a date. */
    public val ClosesUndated: StringKey = StringKey("gdpr.ui.closes_undated")

    /** It cannot be cancelled from here. */
    public val NotFromHere: StringKey = StringKey("gdpr.ui.not_from_here")

    /** "Cancel the closure". */
    public val Cancel: StringKey = StringKey("gdpr.closure.cancel")

    /** "Closure cancelled…". */
    public val Cancelled: StringKey = StringKey("gdpr.closure.cancelled")

    /** The last attempt to cancel failed, with nothing more to say. */
    public val CancelFailed: StringKey = StringKey("gdpr.ui.cancel_failed")

    /** The time to cancel is over. */
    public val TooLate: StringKey = StringKey("gdpr.ui.too_late")

    /** There is no closure to cancel. */
    public val NothingToCancel: StringKey = StringKey("gdpr.ui.nothing_to_cancel")

    /** No answer came. */
    public val Unconfirmed: StringKey = StringKey("gdpr.ui.unconfirmed")

    /** "Check again". */
    public val Recheck: StringKey = StringKey("gdpr.ui.recheck")

    /** A closure already runs. */
    public val AlreadyRunning: StringKey = StringKey("gdpr.ui.already_running")

    /** A legal hold. */
    public val LegalHold: StringKey = StringKey("gdpr.ui.legal_hold")

    /** Too many requests. */
    public val RateLimited: StringKey = StringKey("gdpr.ui.rate_limited")

    /** The server cannot do it now. */
    public val Unavailable: StringKey = StringKey("gdpr.ui.unavailable")

    /** The host could not confirm that it is them. */
    public val NotConfirmed: StringKey = StringKey("gdpr.ui.not_confirmed")

    /** This device cannot keep the token. */
    public val CannotKeep: StringKey = StringKey("gdpr.ui.cannot_keep")

    /** A page on another origin. */
    public val CrossOrigin: StringKey = StringKey("gdpr.ui.cross_origin")

    /** No connection. */
    public val Network: StringKey = StringKey("gdpr.ui.network")

    /** Anything else. */
    public val Failed: StringKey = StringKey("gdpr.ui.failed")

    /** `{day}`, `{month}` and `{year}` in the order of the language. */
    public val Date: StringKey = StringKey("gdpr.ui.date")

    /** The months as they stand in [Date], January first. */
    public val Months: List<StringKey> = (1..12).map { StringKey("gdpr.ui.month.$it") }
}

private fun months(vararg names: String): Map<String, String> = names.withIndex().associate { (i, name) -> "gdpr.ui.month.${i + 1}" to name }

private val EN: Map<String, String> = mapOf(
    "gdpr.privacy.heading" to "Privacy",
    "gdpr.closure.heading" to "Close your account",
    "gdpr.closure.explain" to
        "Closing signs you out on every device. We tell you the date your account closes; until then you can cancel.",
    "gdpr.closure.initiate" to "Close account",
    "gdpr.closure.confirm_title" to "Close your account?",
    "gdpr.closure.confirm_body" to
        "You will be signed out on every device right away. Until the closing date you can cancel: sign in on this device, and we will offer it.",
    "gdpr.closure.confirm_ok" to "Close account",
    "gdpr.closure.confirm_cancel" to "Keep account",
    "gdpr.closure.scheduled" to "Your account closes on {date}.",
    "gdpr.closure.cancel" to "Cancel the closure",
    "gdpr.closure.cancelled" to "Closure cancelled. Sign in to go on using your account.",
    "gdpr.ui.confirm.while_open" to "This works only until you close the app or, in a browser, close or reload this page.",
    "gdpr.ui.confirm.understood" to "I understand and want to close my account",
    "gdpr.ui.confirm.understood_first" to "Tick the box above first.",
    "gdpr.ui.confirming" to "Confirming that it is you…",
    "gdpr.ui.closing" to "Requesting the closure…",
    "gdpr.ui.requested" to "Closure requested",
    "gdpr.ui.closes_undated" to "The closure of your account has been requested.",
    "gdpr.ui.not_from_here" to "It cannot be cancelled from this device. To keep your account, contact support.",
    "gdpr.ui.cancel_failed" to "The closure was not cancelled. Try again.",
    "gdpr.ui.too_late" to "The time to cancel this closure is over.",
    "gdpr.ui.nothing_to_cancel" to "There is no closure to cancel. Try signing in again.",
    "gdpr.ui.unconfirmed" to "No answer came, so we do not know whether the closure was requested. Check before you try again.",
    "gdpr.ui.recheck" to "Check",
    "gdpr.ui.already_running" to "A closure of this account is already under way.",
    "gdpr.ui.legal_hold" to "This account cannot be closed now: we are required by law to keep it. Contact support for details.",
    "gdpr.ui.rate_limited" to "Too many attempts. Try again later.",
    "gdpr.ui.unavailable" to "Accounts cannot be closed right now. Nothing was changed. Try again later.",
    "gdpr.ui.not_confirmed" to "We could not confirm that it is you. Nothing was changed.",
    "gdpr.ui.cannot_keep" to
        "This device cannot store what is needed to cancel later, so the closure was not requested. Try on another device.",
    "gdpr.ui.cross_origin" to "Your account cannot be closed on this site. Close it in the app.",
    "gdpr.ui.network" to "No connection. The closure was not requested. Try again.",
    "gdpr.ui.failed" to "The closure was not requested. Try again later.",
    "gdpr.ui.date" to "{month} {day}, {year}",
) + months(
    "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
)

private val RU: Map<String, String> = mapOf(
    "gdpr.privacy.heading" to "Конфиденциальность",
    "gdpr.closure.heading" to "Закрыть аккаунт",
    "gdpr.closure.explain" to
        "При закрытии вы выйдете из аккаунта на всех устройствах. Мы покажем дату закрытия; до неё закрытие можно отменить.",
    "gdpr.closure.initiate" to "Закрыть аккаунт",
    "gdpr.closure.confirm_title" to "Закрыть аккаунт?",
    "gdpr.closure.confirm_body" to
        "Вы сразу выйдете из аккаунта на всех устройствах. До даты закрытия его можно отменить: войдите на этом устройстве, и мы это предложим.",
    "gdpr.closure.confirm_ok" to "Закрыть аккаунт",
    "gdpr.closure.confirm_cancel" to "Оставить аккаунт",
    "gdpr.closure.scheduled" to "Ваш аккаунт закроется {date}.",
    "gdpr.closure.cancel" to "Отменить закрытие",
    "gdpr.closure.cancelled" to "Закрытие отменено. Войдите, чтобы пользоваться аккаунтом дальше.",
    "gdpr.ui.confirm.while_open" to "Это возможно, только пока вы не закроете приложение, а в браузере — не закроете и не обновите эту страницу.",
    "gdpr.ui.confirm.understood" to "Я понимаю и хочу закрыть аккаунт",
    "gdpr.ui.confirm.understood_first" to "Сначала поставьте отметку выше.",
    "gdpr.ui.confirming" to "Подтверждаем, что это вы…",
    "gdpr.ui.closing" to "Запрашиваем закрытие…",
    "gdpr.ui.requested" to "Закрытие запрошено",
    "gdpr.ui.closes_undated" to "Закрытие вашего аккаунта запрошено.",
    "gdpr.ui.not_from_here" to "С этого устройства его не отменить. Чтобы сохранить аккаунт, обратитесь в поддержку.",
    "gdpr.ui.cancel_failed" to "Закрытие не отменено. Попробуйте ещё раз.",
    "gdpr.ui.too_late" to "Время, когда закрытие можно было отменить, истекло.",
    "gdpr.ui.nothing_to_cancel" to "Отменять нечего. Попробуйте войти ещё раз.",
    "gdpr.ui.unconfirmed" to "Ответ не пришёл, и неизвестно, запрошено ли закрытие. Проверьте, прежде чем повторять.",
    "gdpr.ui.recheck" to "Проверить",
    "gdpr.ui.already_running" to "Закрытие этого аккаунта уже идёт.",
    "gdpr.ui.legal_hold" to "Сейчас этот аккаунт нельзя закрыть: мы обязаны хранить его по закону. Подробности — в поддержке.",
    "gdpr.ui.rate_limited" to "Слишком много попыток. Попробуйте позже.",
    "gdpr.ui.unavailable" to "Сейчас закрыть аккаунт нельзя. Ничего не изменилось. Попробуйте позже.",
    "gdpr.ui.not_confirmed" to "Не удалось подтвердить, что это вы. Ничего не изменилось.",
    "gdpr.ui.cannot_keep" to
        "Это устройство не может сохранить то, что нужно для отмены, поэтому закрытие не запрошено. Попробуйте на другом устройстве.",
    "gdpr.ui.cross_origin" to "На этом сайте аккаунт закрыть нельзя. Закройте его в приложении.",
    "gdpr.ui.network" to "Нет связи. Закрытие не запрошено. Попробуйте ещё раз.",
    "gdpr.ui.failed" to "Закрытие не запрошено. Попробуйте позже.",
    "gdpr.ui.date" to "{day} {month} {year} года",
) + months(
    "января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря",
)

/** This library's copy in English and Russian. */
public val GdprUiBundle: I18nBundle = I18nBundle(namespace = "gdpr", locales = mapOf("en" to { EN }, "ru" to { RU }))

/** The error catalogs of this library: the contract's English texts. */
public fun gdprErrorCatalogs(): List<ErrorCatalog> = listOf(GdprErrorCatalog)
