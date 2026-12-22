package stapel.push.ui

internal const val OFFER_PREFIX = "stapel.push.offer.install."

internal val OFFER_EN: Map<String, String> = mapOf(
    "${OFFER_PREFIX}title" to "Install the app",
    "${OFFER_PREFIX}body" to "Add the app to your home screen: it opens like any other app and can notify you.",
    "${OFFER_PREFIX}manual_body" to "Tap Share, then \"Add to Home Screen\". Open the app from there to get notifications.",
    "${OFFER_PREFIX}install" to "Install",
    "${OFFER_PREFIX}got_it" to "Got it",
    "${OFFER_PREFIX}later" to "Not now",
    "${OFFER_PREFIX}never" to "Don't ask again",
)

internal val OFFER_RU: Map<String, String> = mapOf(
    "${OFFER_PREFIX}title" to "Установите приложение",
    "${OFFER_PREFIX}body" to "Добавьте приложение на главный экран: оно будет открываться как обычное и сможет присылать уведомления.",
    "${OFFER_PREFIX}manual_body" to "Нажмите «Поделиться», затем «На экран «Домой»». Откройте приложение оттуда, чтобы получать уведомления.",
    "${OFFER_PREFIX}install" to "Установить",
    "${OFFER_PREFIX}got_it" to "Понятно",
    "${OFFER_PREFIX}later" to "Не сейчас",
    "${OFFER_PREFIX}never" to "Больше не спрашивать",
)
