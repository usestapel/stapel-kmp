package stapel.permissions.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import stapel.i18n.I18nBundle
import stapel.i18n.I18nDictionary
import stapel.permissions.PermissionScenario
import stapel.permissions.PromptStep
import stapel.permissions.PromptTexts
import stapel.permissions.StepTexts
import stapel.ui.LocalStapelStrings

/** One kind's generic copy: the ask title and rationale, the refusal title and rationale. */
private class KindCopy(val askTitle: String, val askRationale: String, val deniedTitle: String, val deniedRationale: String)

private val EN_KINDS: Map<String, KindCopy> = mapOf(
    "notifications" to KindCopy(
        "Turn on notifications?", "We will let you know when something needs your attention.",
        "Notifications are off", "To get notified, allow notifications for this app in the system settings.",
    ),
    "notifications.provisional" to KindCopy(
        "Turn on notifications?", "We will let you know when something needs your attention.",
        "Notifications are off", "To get notified, allow notifications for this app in the system settings.",
    ),
    "microphone" to KindCopy(
        "Allow the microphone?", "The microphone is needed to record voice messages.",
        "The microphone is off", "To record, allow the microphone for this app in the system settings.",
    ),
    "camera" to KindCopy(
        "Allow the camera?", "The camera is needed to take photos and videos.",
        "The camera is off", "To take photos, allow the camera for this app in the system settings.",
    ),
    "photos.read" to KindCopy(
        "Allow access to your photos?", "Access to your photos is needed to choose pictures to share.",
        "Photo access is off", "To choose photos, allow photo access for this app in the system settings.",
    ),
    "photos.add" to KindCopy(
        "Allow saving to your photos?", "This lets the app save pictures to your photo library.",
        "Saving photos is off", "To save pictures, allow it for this app in the system settings.",
    ),
    "photos.pick" to KindCopy(
        "Choose photos", "Pick the photos you want to share.",
        "Photo access is off", "To choose photos, allow photo access for this app in the system settings.",
    ),
    "location.when_in_use" to KindCopy(
        "Allow your location?", "Your location is used to show what is near you while you use the app.",
        "Location is off", "To use your location, allow it for this app in the system settings.",
    ),
    "location.always" to KindCopy(
        "Allow location in the background?", "Your location is used even when the app is closed, for alerts about places near you.",
        "Background location is off", "To use it, choose \"Always\" for this app's location in the system settings.",
    ),
    "contacts" to KindCopy(
        "Allow access to your contacts?", "Your contacts are used to find people you know.",
        "Contacts access is off", "To find people you know, allow contacts for this app in the system settings.",
    ),
    "calendar" to KindCopy(
        "Allow access to your calendar?", "Your calendar is used to add events and avoid clashes.",
        "Calendar access is off", "To add events, allow the calendar for this app in the system settings.",
    ),
    "bluetooth" to KindCopy(
        "Allow Bluetooth?", "Bluetooth is needed to connect to nearby devices.",
        "Bluetooth is off", "To connect to devices, allow Bluetooth for this app in the system settings.",
    ),
    "motion" to KindCopy(
        "Allow motion and fitness?", "Your activity is used to count steps and track workouts.",
        "Motion access is off", "To track activity, allow motion and fitness for this app in the system settings.",
    ),
    "tracking" to KindCopy(
        "Allow tracking?", "This lets the app use activity from other apps and websites to tailor what you see.",
        "Tracking is off", "To change it, allow tracking for this app in the system settings.",
    ),
    GENERIC to KindCopy(
        "Allow access?", "This feature needs a permission to work.",
        "Access is off", "To use this feature, allow it for this app in the system settings.",
    ),
)

private val RU_KINDS: Map<String, KindCopy> = mapOf(
    "notifications" to KindCopy(
        "Включить уведомления?", "Сообщим, когда что-то потребует вашего внимания.",
        "Уведомления выключены", "Чтобы получать уведомления, разрешите их этому приложению в настройках системы.",
    ),
    "notifications.provisional" to KindCopy(
        "Включить уведомления?", "Сообщим, когда что-то потребует вашего внимания.",
        "Уведомления выключены", "Чтобы получать уведомления, разрешите их этому приложению в настройках системы.",
    ),
    "microphone" to KindCopy(
        "Разрешить микрофон?", "Микрофон нужен, чтобы записывать голосовые сообщения.",
        "Микрофон выключен", "Чтобы записывать, разрешите микрофон этому приложению в настройках системы.",
    ),
    "camera" to KindCopy(
        "Разрешить камеру?", "Камера нужна, чтобы снимать фото и видео.",
        "Камера выключена", "Чтобы снимать, разрешите камеру этому приложению в настройках системы.",
    ),
    "photos.read" to KindCopy(
        "Разрешить доступ к фото?", "Доступ к фото нужен, чтобы выбирать снимки для отправки.",
        "Доступ к фото выключен", "Чтобы выбирать фото, разрешите доступ этому приложению в настройках системы.",
    ),
    "photos.add" to KindCopy(
        "Разрешить сохранять фото?", "Так приложение сможет сохранять снимки в вашу галерею.",
        "Сохранение фото выключено", "Чтобы сохранять снимки, разрешите это приложению в настройках системы.",
    ),
    "photos.pick" to KindCopy(
        "Выберите фото", "Отметьте снимки, которые хотите отправить.",
        "Доступ к фото выключен", "Чтобы выбирать фото, разрешите доступ этому приложению в настройках системы.",
    ),
    "location.when_in_use" to KindCopy(
        "Разрешить геолокацию?", "Геолокация нужна, чтобы показывать то, что рядом, пока вы в приложении.",
        "Геолокация выключена", "Чтобы использовать геолокацию, разрешите её этому приложению в настройках системы.",
    ),
    "location.always" to KindCopy(
        "Разрешить геолокацию в фоне?", "Геолокация используется и при закрытом приложении — для оповещений о местах рядом.",
        "Геолокация в фоне выключена", "Чтобы включить, выберите «Всегда» для геолокации этого приложения в настройках системы.",
    ),
    "contacts" to KindCopy(
        "Разрешить доступ к контактам?", "Контакты нужны, чтобы найти знакомых.",
        "Доступ к контактам выключен", "Чтобы найти знакомых, разрешите контакты этому приложению в настройках системы.",
    ),
    "calendar" to KindCopy(
        "Разрешить доступ к календарю?", "Календарь нужен, чтобы добавлять события и избегать накладок.",
        "Доступ к календарю выключен", "Чтобы добавлять события, разрешите календарь этому приложению в настройках системы.",
    ),
    "bluetooth" to KindCopy(
        "Разрешить Bluetooth?", "Bluetooth нужен, чтобы подключаться к устройствам рядом.",
        "Bluetooth выключен", "Чтобы подключаться к устройствам, разрешите Bluetooth этому приложению в настройках системы.",
    ),
    "motion" to KindCopy(
        "Разрешить «Движение и фитнес»?", "Данные об активности нужны, чтобы считать шаги и тренировки.",
        "Доступ к активности выключен", "Чтобы отслеживать активность, разрешите «Движение и фитнес» в настройках системы.",
    ),
    "tracking" to KindCopy(
        "Разрешить отслеживание?", "Так приложение сможет учитывать вашу активность в других приложениях и на сайтах.",
        "Отслеживание выключено", "Чтобы изменить это, разрешите отслеживание этому приложению в настройках системы.",
    ),
    GENERIC to KindCopy(
        "Разрешить доступ?", "Этой функции нужно разрешение.",
        "Доступ выключен", "Чтобы пользоваться функцией, разрешите её этому приложению в настройках системы.",
    ),
)

/** The kind id of the fallback copy for kinds without their own (`stapel.permissions.generic.…`). */
internal const val GENERIC: String = "generic"

private class Buttons(val proceed: String, val notNow: String, val settings: String, val never: String)

private val EN_BUTTONS = Buttons("Continue", "Not now", "Open settings", "Don't show again")
private val RU_BUTTONS = Buttons("Продолжить", "Не сейчас", "Открыть настройки", "Больше не показывать")

private fun dictionary(kinds: Map<String, KindCopy>, buttons: Buttons): I18nDictionary = buildMap {
    for ((id, copy) in kinds) {
        val keys = PromptTexts.keys(id)
        fun put(step: StepTexts, title: String, rationale: String, primary: String, secondary: String) {
            put(step.title, title)
            put(step.rationale, rationale)
            put(step.primary, primary)
            put(step.secondary, secondary)
        }
        put(keys.ask, copy.askTitle, copy.askRationale, buttons.proceed, buttons.notNow)
        put(keys.deniedSoft, copy.deniedTitle, copy.deniedRationale, buttons.settings, buttons.notNow)
        put(keys.deniedDestructive, copy.deniedTitle, copy.deniedRationale, buttons.settings, buttons.never)
    }
}

private val EN: I18nDictionary by lazy { dictionary(EN_KINDS, EN_BUTTONS) }
private val RU: I18nDictionary by lazy { dictionary(RU_KINDS, RU_BUTTONS) }

/**
 * The default copy (`stapel.permissions.<kind>.<step>.<part>`), in English and Russian: generic texts
 * for every predefined kind and for any other (`generic`). Register it with the app's strings
 * (`StapelStrings { register(PermissionsUiBundle) }`) to override entries; an app's own scenario keys
 * ([PromptTexts.keys]) win over the kind's, which win over the generic copy. Unregistered, the host
 * still shows this copy (Russian under a Russian locale, else English) instead of raw keys.
 */
public val PermissionsUiBundle: I18nBundle = I18nBundle(
    namespace = PromptTexts.PREFIX,
    locales = mapOf("en" to { EN }, "ru" to { RU }),
)

/** Which part of a step's copy. */
internal enum class Part { Title, Rationale, Primary, Secondary }

private fun StepTexts.key(part: Part): String = when (part) {
    Part.Title -> title
    Part.Rationale -> rationale
    Part.Primary -> primary
    Part.Secondary -> secondary
}

/**
 * The copy of [part] of [step] for [scenario]: the scenario's key, then its kind's default key, then
 * the generic key — each from the app's strings first, then this module's copy for the active language.
 */
@Composable
internal fun promptText(scenario: PermissionScenario, step: PromptStep, part: Part): String {
    val strings = LocalStapelStrings.current
    val locale by strings.locale.collectAsState()
    val own = if (locale.substringBefore('-').substringBefore('_').lowercase() == "ru") RU else EN
    val candidates = listOf(scenario.texts, PromptTexts.forKind(scenario.kind), PromptTexts.keys(GENERIC)).map { it.of(step).key(part) }
    for (key in candidates) {
        strings.lookup(key)?.let { return it }
        own[key]?.let { return it }
    }
    return candidates.first()
}

/** Every default key, for the completeness test. */
internal val DEFAULT_KEYS_EN: Set<String> get() = EN.keys
internal val DEFAULT_KEYS_RU: Set<String> get() = RU.keys

/** The kinds with their own copy. */
internal val KINDS_WITH_COPY: Set<String> get() = EN_KINDS.keys - GENERIC

/** The ids of the predefined kinds (declared by the per-kind artifacts, which this module does not depend on). */
internal fun predefinedIds(): Set<String> = setOf(
    "notifications", "notifications.provisional", "microphone", "camera", "photos.read", "photos.add", "photos.pick",
    "location.when_in_use", "location.always", "contacts", "calendar", "bluetooth", "motion", "tracking",
)
