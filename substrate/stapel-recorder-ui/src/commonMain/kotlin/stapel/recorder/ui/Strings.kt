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
    "failed.permission" to "Access to the microphone is off.",
    "failed.other" to "Please try again.",
    "back" to "Back",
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
    "paused" to "Пауза",
    "interrupted" to "Запись прервана",
    "interrupted.call" to "Запись прервана звонком",
    "pause" to "Пауза",
    "resume" to "Продолжить",
    "stop" to "Остановить и сохранить",
    "saving" to "Сохраняем…",
    "disk_full" to "Место закончилось. Сохраняем записанное…",
    "ready.title" to "Запись сохранена",
    "done" to "Готово",
    "failed.title" to "Записать не получилось",
    "failed.busy" to "Уже идёт другая запись.",
    "failed.account" to "Войдите, чтобы записывать.",
    "failed.permission" to "Доступ к микрофону выключен.",
    "failed.other" to "Попробуйте ещё раз.",
    "back" to "Назад",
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
    "failed.permission" to "El acceso al micrófono está desactivado.",
    "failed.other" to "Inténtalo de nuevo.",
    "back" to "Atrás",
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
