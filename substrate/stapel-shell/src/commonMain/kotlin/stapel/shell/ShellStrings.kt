package stapel.shell

import stapel.i18n.I18nBundle

/**
 * The shell's own words (the detail placeholder, the wait screen, «More», back, the unavailable screen) in
 * en and ru. `stapelApp { }` registers it before the bricks' bundles; an app overrides single keys in its own.
 */
public val ShellBundle: I18nBundle = I18nBundle(
    namespace = "shell",
    locales = mapOf(
        "en" to {
            mapOf(
                "shell.detail.empty" to "Pick an item on the left",
                "shell.waiting" to "Loading…",
                "shell.nav.more" to "More",
                "shell.nav.back" to "Back",
                "shell.unavailable.no_screen" to "This screen is not available in the app",
                "shell.unavailable.missing" to "This screen needs",
            )
        },
        "ru" to {
            mapOf(
                "shell.detail.empty" to "Выберите раздел слева",
                "shell.waiting" to "Загрузка…",
                "shell.nav.more" to "Ещё",
                "shell.nav.back" to "Назад",
                "shell.unavailable.no_screen" to "Этот экран недоступен в приложении",
                "shell.unavailable.missing" to "Для этого экрана нужно",
            )
        },
    ),
)
