package stapel.showcase.stories.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import stapel.camera.CameraCaptureScreen
import stapel.camera.CameraMemory
import stapel.camera.CameraPermission
import stapel.camera.CameraUiBundle
import stapel.camera.CaptureFailure
import stapel.camera.CaptureSession
import stapel.camera.CaptureState
import stapel.camera.FakeCameraPort
import stapel.camera.PhotoRequest
import stapel.permissions.ui.PermissionsUiBundle
import stapel.showcase.CanvasOptions
import stapel.showcase.Knob
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryState

/** The screen's states a reviewer can switch between. */
private enum class Shown {
    Rationale,
    Starting,
    LiveSeveral,
    LiveOne,
    Front,
    Review,
    Denied,
    Busy,
}

private val shownKnob = Knob.enumOf("state", "State", Shown.LiveSeveral)

private fun state(id: String, title: String, shown: Shown, locale: String? = null, rtl: Boolean = false, wide: Boolean = false) =
    StoryState(id, title, values = mapOf(shownKnob.key to shown), rtl = rtl, locale = locale, width = if (wide) 1024.dp else null)

/** A fake camera scripted to reach [shown], and the session driven there. */
@Composable
private fun Scripted(shown: Shown) {
    val scope = rememberCoroutineScope()
    val session = remember(shown) {
        val port = FakeCameraPort(
            cameras = if (shown == Shown.LiveOne) listOf(FakeCameraPort.BACK) else listOf(FakeCameraPort.BACK, FakeCameraPort.ULTRA_WIDE, FakeCameraPort.FRONT),
            permission = when (shown) {
                Shown.Rationale -> CameraPermission.Prompt
                Shown.Denied -> CameraPermission.Denied
                else -> CameraPermission.Granted
            },
        )
        if (shown == Shown.Starting) port.firstFrame = null
        if (shown == Shown.Busy) port.openFailure = CaptureFailure.InUse
        if (shown == Shown.Rationale) port.gate = CompletableDeferred()
        val request = PhotoRequest(facing = if (shown == Shown.Front) stapel.camera.CameraFacing.Front else null)
        // A memory of its own: a story never inherits another story's camera.
        // Started before the first frame, so the screenshot shows the settled state, not its entrance.
        CaptureSession(port, request, scope, memory = StoryMemory()).also { it.start() }
    }
    DisposableEffect(session) {
        onDispose { session.close() }
    }
    LaunchedEffect(session) {
        if (shown == Shown.Review) {
            session.state.first { it is CaptureState.Live }
            session.shoot()
        }
    }
    CameraCaptureScreen(session)
}

private class StoryMemory : CameraMemory {
    private var last: stapel.camera.RememberedCamera? = null

    override fun recall() = last

    override fun remember(camera: stapel.camera.RememberedCamera) {
        last = camera
    }
}

private val capture = Story(
    "capture", "Capture screen", "Camera", StoryKind.Screen,
    description = "The in-app camera: our rationale before the browser's prompt, the live picture between a top bar " +
        "(close, the camera picker when there are several cameras) and the white shutter, the photo under review with " +
        "use / retake, and the failure panel that hands over to the system camera. Always dark. The picture here is a " +
        "scripted test card (FakeCameraPort); in a browser it is the camera's <video>.",
    states = listOf(
        state("default", "Live, three cameras", Shown.LiveSeveral),
        state("one-camera", "Live, one camera (no picker)", Shown.LiveOne),
        state("front", "Front camera (mirrored preview)", Shown.Front),
        state("rationale", "Rationale before the prompt", Shown.Rationale),
        state("starting", "Starting", Shown.Starting),
        state("review", "Photo under review", Shown.Review),
        state("denied", "Camera blocked", Shown.Denied),
        state("busy", "Camera busy", Shown.Busy),
        state("ru", "Russian, blocked", Shown.Denied, locale = "ru"),
        state("ru-review", "Russian, review", Shown.Review, locale = "ru"),
        state("wide", "Wide window", Shown.LiveSeveral, wide = true),
    ),
    knobs = listOf(shownKnob),
    canvas = CanvasOptions(padding = 0.dp, height = 640.dp),
    snippet = "val takePhoto = rememberCaptureScreen { result ->\n" +
        "    when (result) {\n" +
        "        is PhotoCaptureResult.Captured -> upload(result.photo.toImageSource())\n" +
        "        is PhotoCaptureResult.Fallback, PhotoCaptureResult.SystemCamera -> systemCamera.open()\n" +
        "        PhotoCaptureResult.Cancelled -> Unit\n" +
        "    }\n" +
        "}",
) {
    Scripted(value(shownKnob))
}

/** The camera's stories. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "camera",
    title = "Camera",
    stories = listOf(capture),
    environment = StoryEnvironment(bundles = listOf(CameraUiBundle, PermissionsUiBundle), locales = listOf("en", "ru")),
)
