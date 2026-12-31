package stapel.recorder.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import stapel.i18n.I18nBundle
import stapel.i18n.I18nDictionary
import stapel.ui.LocalStapelStrings

private const val PREFIX = "stapel.recorder."

private fun dictionary(vararg entries: Pair<String, String>): I18nDictionary = entries.associate { (PREFIX + it.first) to it.second }

private val EN = dictionary(
    "unavailable.title" to "Recording is not available yet",
    "unavailable.body" to "We are still building it.",
    "impossible.title" to "Recording is not possible on this device",
    "idle.title" to "Ready to record",
    "idle.permission" to "You will be asked for access to the microphone.",
    "record" to "Record",
    "preparing" to "Getting ready…",
    "recording" to "Recording",
    "paused" to "Paused",
    "interrupted" to "Recording interrupted",
    "interrupted.call" to "Interrupted by a call",
    "pause" to "Pause",
    "resume" to "Continue",
    "stop" to "Stop and save",
    "saving" to "Saving…",
    "disk_full" to "No space left. Saving what was recorded…",
    "ready.title" to "Recording saved",
    "done" to "Done",
    "failed.title" to "The recording did not work",
    "failed.busy" to "Another recording is running.",
    "failed.account" to "Sign in to record.",
    "failed.other" to "Please try again.",
    "back" to "Back",
    "idle.permission.other" to "You will be asked for access to the sound.",
    "interrupted.source" to "The sound source was disconnected",
    "resume.wait" to "You can continue when the interruption is over",
    "refused.title" to "Access to the microphone is off",
    "refused.title.other" to "Access to the sound is off",
    "refused.body" to "Allow it in the system settings to record.",
    "refused.policy" to "The settings of this device do not allow it.",
    "settings" to "Open settings",
    "check" to "Check again",
    "kept" to "What was recorded before that is kept:",
    "failed.full" to "There is not enough space on the device.",
    "failed.storage" to "The device is not ready yet. Unlock it and try again.",
    "failed.discarded" to "The recording was deleted.",
)

private val RU = dictionary(
    "unavailable.title" to "Запись пока недоступна",
    "unavailable.body" to "Мы ещё делаем её.",
    "impossible.title" to "На этом устройстве запись невозможна",
    "idle.title" to "Всё готово к записи",
    "idle.permission" to "Понадобится доступ к микрофону.",
    "record" to "Записать",
    "preparing" to "Готовимся…",
    "recording" to "Идёт запись",
    "paused" to "На паузе",
    "interrupted" to "Запись прервана",
    "interrupted.call" to "Запись прервана звонком",
    "pause" to "Приостановить",
    "resume" to "Продолжить",
    "stop" to "Остановить и сохранить",
    "saving" to "Сохраняем…",
    "disk_full" to "Место закончилось. Сохраняем записанное…",
    "ready.title" to "Запись сохранена",
    "done" to "Готово",
    "failed.title" to "Записать не получилось",
    "failed.busy" to "Уже идёт другая запись.",
    "failed.account" to "Войдите, чтобы записывать.",
    "failed.other" to "Попробуйте ещё раз.",
    "back" to "Назад",
    "idle.permission.other" to "Понадобится доступ к звуку.",
    "interrupted.source" to "Источник звука отключился",
    "resume.wait" to "Продолжить можно, когда помеха закончится",
    "refused.title" to "Доступ к микрофону выключен",
    "refused.title.other" to "Доступ к звуку выключен",
    "refused.body" to "Чтобы записывать, разрешите его в настройках системы.",
    "refused.policy" to "Настройки этого устройства его запрещают.",
    "settings" to "Открыть настройки",
    "check" to "Проверить ещё раз",
    "kept" to "Записанное до этого сохранено:",
    "failed.full" to "На устройстве не хватает места.",
    "failed.storage" to "Устройство ещё не готово. Разблокируйте его и попробуйте снова.",
    "failed.discarded" to "Запись удалена.",
)

private val ES = dictionary(
    "unavailable.title" to "La grabación aún no está disponible",
    "unavailable.body" to "Todavía la estamos preparando.",
    "impossible.title" to "En este dispositivo no se puede grabar",
    "idle.title" to "Todo listo para grabar",
    "idle.permission" to "Se te pedirá acceso al micrófono.",
    "record" to "Grabar",
    "preparing" to "Preparando…",
    "recording" to "Grabando",
    "paused" to "En pausa",
    "interrupted" to "Grabación interrumpida",
    "interrupted.call" to "Interrumpida por una llamada",
    "pause" to "Pausar",
    "resume" to "Continuar",
    "stop" to "Detener y guardar",
    "saving" to "Guardando…",
    "disk_full" to "No queda espacio. Guardando lo grabado…",
    "ready.title" to "Grabación guardada",
    "done" to "Listo",
    "failed.title" to "No se pudo grabar",
    "failed.busy" to "Ya hay otra grabación en curso.",
    "failed.account" to "Inicia sesión para grabar.",
    "failed.other" to "Inténtalo de nuevo.",
    "back" to "Atrás",
    "idle.permission.other" to "Se te pedirá acceso al sonido.",
    "interrupted.source" to "La fuente de sonido se desconectó",
    "resume.wait" to "Podrás continuar cuando termine la interrupción",
    "refused.title" to "El acceso al micrófono está desactivado",
    "refused.title.other" to "El acceso al sonido está desactivado",
    "refused.body" to "Permítelo en los ajustes del sistema para grabar.",
    "refused.policy" to "Los ajustes de este dispositivo no lo permiten.",
    "settings" to "Abrir ajustes",
    "check" to "Comprobar de nuevo",
    "kept" to "Lo grabado hasta entonces se conserva:",
    "failed.full" to "No hay suficiente espacio en el dispositivo.",
    "failed.storage" to "El dispositivo aún no está listo. Desbloquéalo e inténtalo de nuevo.",
    "failed.discarded" to "La grabación se eliminó.",
)

/** The screen's copy (`stapel.recorder.<key>`) in English, Russian and Spanish; register it to override entries. */
public val RecorderUiBundle: I18nBundle = I18nBundle(
    namespace = "stapel.recorder",
    locales = mapOf("en" to { EN }, "ru" to { RU }, "es" to { ES }),
)

internal val DICTIONARIES: List<I18nDictionary> get() = listOf(EN, RU, ES)

/** The app's strings first, then this module's copy for the language, also when nobody registered the bundle. */
@Composable
internal fun recorderTexts(): (String) -> String {
    val strings = LocalStapelStrings.current
    val locale by strings.locale.collectAsState()
    val own = when (locale.substringBefore('-').substringBefore('_').lowercase()) {
        "ru" -> RU
        "es" -> ES
        else -> EN
    }
    return { part -> strings.lookup(PREFIX + part) ?: own[PREFIX + part] ?: (PREFIX + part) }
}
