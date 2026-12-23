package stapel.push.ui

internal const val OFFER_PREFIX = "stapel.push.offer.install."

internal const val TURN_ON_PREFIX = "stapel.push.offer.turn_on."

internal val OFFER_EN: Map<String, String> = mapOf(
    "${OFFER_PREFIX}title" to "Install the app",
    "${OFFER_PREFIX}body" to "Add the app to your home screen: it opens like any other app and can notify you.",
    "${OFFER_PREFIX}manual_body" to "Tap Share, then \"Add to Home Screen\". Open the app from there to get notifications.",
    "${OFFER_PREFIX}install" to "Install",
    "${OFFER_PREFIX}got_it" to "Got it",
    "${OFFER_PREFIX}later" to "Not now",
    "${OFFER_PREFIX}never" to "Don't ask again",
    "${TURN_ON_PREFIX}title" to "Turn on notifications?",
    "${TURN_ON_PREFIX}body" to "Get notified on this device when something needs your attention. You can turn them off in the settings at any time.",
    "${TURN_ON_PREFIX}turn_on" to "Turn on",
    "${TURN_ON_PREFIX}later" to "Not now",
    "${TURN_ON_PREFIX}never" to "Don't ask again",
)

internal val OFFER_RU: Map<String, String> = mapOf(
    "${OFFER_PREFIX}title" to "Установите приложение",
    "${OFFER_PREFIX}body" to "Добавьте его на главный экран: оно будет открываться как обычное приложение и сможет присылать уведомления.",
    "${OFFER_PREFIX}manual_body" to "Нажмите «Поделиться», затем «На экран „Домой“». Откройте приложение с главного экрана, чтобы получать уведомления.",
    "${OFFER_PREFIX}install" to "Установить",
    "${OFFER_PREFIX}got_it" to "Понятно",
    "${OFFER_PREFIX}later" to "Не сейчас",
    "${OFFER_PREFIX}never" to "Больше не спрашивать",
    "${TURN_ON_PREFIX}title" to "Включить уведомления?",
    "${TURN_ON_PREFIX}body" to "Мы сообщим на это устройство, когда что-то потребует вашего внимания. Отключить уведомления можно в любой момент в настройках.",
    "${TURN_ON_PREFIX}turn_on" to "Включить",
    "${TURN_ON_PREFIX}later" to "Не сейчас",
    "${TURN_ON_PREFIX}never" to "Больше не спрашивать",
)
