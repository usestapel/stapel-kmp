package stapel.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import stapel.i18n.I18nBundle
import stapel.i18n.StringKey
import stapel.ui.LocalStapelStrings

/** Typed keys of the camera's copy (`stapel.camera.*`), in [CameraUiBundle]. */
public object CameraStrings {
    /** The screen's accessible name. */
    public val Screen: StringKey = StringKey("stapel.camera.screen")

    /** The live picture's accessible name. */
    public val Viewfinder: StringKey = StringKey("stapel.camera.viewfinder")

    /** The white shutter. */
    public val Shutter: StringKey = StringKey("stapel.camera.shutter")

    /** The close button. */
    public val Close: StringKey = StringKey("stapel.camera.close")

    /** The camera picker button. */
    public val SwitchCamera: StringKey = StringKey("stapel.camera.switch")

    /** The picker's title. */
    public val PickerTitle: StringKey = StringKey("stapel.camera.picker.title")

    /** A front camera without a label. */
    public val FrontCamera: StringKey = StringKey("stapel.camera.facing.front")

    /** A back camera without a label. */
    public val BackCamera: StringKey = StringKey("stapel.camera.facing.back")

    /** A camera of unknown direction without a label. */
    public val OtherCamera: StringKey = StringKey("stapel.camera.facing.unknown")

    /** "Starting the camera…". */
    public val Starting: StringKey = StringKey("stapel.camera.starting")

    /** "Waiting for permission…". */
    public val Requesting: StringKey = StringKey("stapel.camera.requesting")

    /** "Use photo". */
    public val UsePhoto: StringKey = StringKey("stapel.camera.use")

    /** "Retake". */
    public val Retake: StringKey = StringKey("stapel.camera.retake")

    /** The photo's accessible name in the review. */
    public val PhotoTaken: StringKey = StringKey("stapel.camera.photo")

    /** "Use the system camera instead". */
    public val UseSystemCamera: StringKey = StringKey("stapel.camera.fallback")

    /** The failure title of [reason]. */
    public fun failureTitle(reason: CaptureFailure): StringKey = StringKey("stapel.camera.failure.${reason.wire}.title")

    /** The failure explanation of [reason]. */
    public fun failureText(reason: CaptureFailure): StringKey = StringKey("stapel.camera.failure.${reason.wire}.text")
}

private val EN: Map<String, String> = mapOf(
    "stapel.camera.screen" to "Camera",
    "stapel.camera.viewfinder" to "Camera view",
    "stapel.camera.shutter" to "Take photo",
    "stapel.camera.close" to "Close camera",
    "stapel.camera.switch" to "Choose camera",
    "stapel.camera.picker.title" to "Camera",
    "stapel.camera.facing.front" to "Front camera",
    "stapel.camera.facing.back" to "Back camera",
    "stapel.camera.facing.unknown" to "Camera",
    "stapel.camera.starting" to "Starting the camera…",
    "stapel.camera.requesting" to "Allow the camera in your browser to continue",
    "stapel.camera.use" to "Use photo",
    "stapel.camera.retake" to "Retake",
    "stapel.camera.photo" to "Photo taken",
    "stapel.camera.fallback" to "Use the system camera instead",
    "stapel.camera.failure.unsupported.title" to "The camera is not available here",
    "stapel.camera.failure.unsupported.text" to "This browser cannot show the camera inside the page. You can still take a photo with your device's camera.",
    "stapel.camera.failure.insecure_context.title" to "The camera is not available here",
    "stapel.camera.failure.insecure_context.text" to "Browsers allow the camera only on secure pages. You can still take a photo with your device's camera.",
    "stapel.camera.failure.denied.title" to "The camera is blocked",
    "stapel.camera.failure.denied.text" to "Camera access is off for this site. To use it here, allow the camera in your browser's site settings (in Safari: the \"aA\" menu, then Website Settings), then open the camera again. Or take the photo with your device's camera.",
    "stapel.camera.failure.no_camera.title" to "No camera found",
    "stapel.camera.failure.no_camera.text" to "No camera is connected or the browser cannot see one.",
    "stapel.camera.failure.in_use.title" to "The camera is busy",
    "stapel.camera.failure.in_use.text" to "Another app may be using the camera. Close it and try again, or use your device's camera.",
    "stapel.camera.failure.timeout.title" to "The camera did not start",
    "stapel.camera.failure.timeout.text" to "The camera took too long to start.",
    "stapel.camera.failure.interrupted.title" to "The camera stopped",
    "stapel.camera.failure.interrupted.text" to "The camera was disconnected or taken by another app.",
    "stapel.camera.failure.error.title" to "The camera did not start",
    "stapel.camera.failure.error.text" to "Something went wrong with the camera.",
)

private val RU: Map<String, String> = mapOf(
    "stapel.camera.screen" to "Камера",
    "stapel.camera.viewfinder" to "Изображение с камеры",
    "stapel.camera.shutter" to "Сделать фото",
    "stapel.camera.close" to "Закрыть камеру",
    "stapel.camera.switch" to "Выбрать камеру",
    "stapel.camera.picker.title" to "Камера",
    "stapel.camera.facing.front" to "Фронтальная камера",
    "stapel.camera.facing.back" to "Основная камера",
    "stapel.camera.facing.unknown" to "Камера",
    "stapel.camera.starting" to "Включаем камеру…",
    "stapel.camera.requesting" to "Разрешите доступ к камере в браузере",
    "stapel.camera.use" to "Использовать",
    "stapel.camera.retake" to "Переснять",
    "stapel.camera.photo" to "Снятое фото",
    "stapel.camera.fallback" to "Снять системной камерой",
    "stapel.camera.failure.unsupported.title" to "Камера здесь недоступна",
    "stapel.camera.failure.unsupported.text" to "Этот браузер не умеет показывать камеру на странице. Фото можно снять камерой устройства.",
    "stapel.camera.failure.insecure_context.title" to "Камера здесь недоступна",
    "stapel.camera.failure.insecure_context.text" to "Браузеры дают камеру только защищённым страницам. Фото можно снять камерой устройства.",
    "stapel.camera.failure.denied.title" to "Доступ к камере запрещён",
    "stapel.camera.failure.denied.text" to "Для этого сайта камера выключена. Чтобы снимать здесь, разрешите камеру в настройках сайта в браузере (в Safari: меню «аА» → «Настройки веб-сайта») и откройте камеру снова. Или снимите фото камерой устройства.",
    "stapel.camera.failure.no_camera.title" to "Камера не найдена",
    "stapel.camera.failure.no_camera.text" to "Камера не подключена или браузер её не видит.",
    "stapel.camera.failure.in_use.title" to "Камера занята",
    "stapel.camera.failure.in_use.text" to "Возможно, камерой пользуется другое приложение. Закройте его и попробуйте снова или снимите камерой устройства.",
    "stapel.camera.failure.timeout.title" to "Камера не включилась",
    "stapel.camera.failure.timeout.text" to "Камера слишком долго не отвечала.",
    "stapel.camera.failure.interrupted.title" to "Камера отключилась",
    "stapel.camera.failure.interrupted.text" to "Камеру отключили или её занял другой процесс.",
    "stapel.camera.failure.error.title" to "Камера не включилась",
    "stapel.camera.failure.error.text" to "С камерой что-то пошло не так.",
)

/**
 * The camera's copy in `en` and `ru`, registered like any bundle (`register(CameraUiBundle)`). Apps add
 * locales or override entries. Unregistered, the screen still shows this copy instead of raw keys.
 */
public val CameraUiBundle: I18nBundle = I18nBundle(
    namespace = "stapel.camera",
    locales = mapOf("en" to { EN }, "ru" to { RU }),
)

/** [key] from the app's strings, else this module's own copy for the active language, else English. */
@Composable
internal fun cameraString(key: StringKey): String {
    val strings = LocalStapelStrings.current
    val locale by strings.locale.collectAsState()
    strings.lookup(key.key)?.let { return it }
    val own = if (locale.substringBefore('-').substringBefore('_').lowercase() == "ru") RU else EN
    return own[key.key] ?: EN[key.key] ?: key.key
}

/** Every key of each locale, for the completeness test. */
internal val CAMERA_EN_KEYS: Set<String> get() = EN.keys
internal val CAMERA_RU_KEYS: Set<String> get() = RU.keys
