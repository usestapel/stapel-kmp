package stapel.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import stapel.permissions.PermissionPromptStore

/**
 * The in-app camera as a suspend call, for code outside composition (a view model, an upload flow):
 * `when (val r = capture.capturePhoto()) { … }`. A [PhotoCaptureHost] placed once near the app root
 * draws the screen while a capture runs. Calls queue: one camera at a time.
 *
 * @param port the platform camera ([platformCameraPort] by default).
 * @param memory where the last chosen camera is kept.
 */
@Stable
public class PhotoCapture(
    private val port: CameraPort = platformCameraPort(),
    private val memory: CameraMemory = CameraMemory.InPage,
) {
    internal class Pending(val request: PhotoRequest, val done: CompletableDeferred<PhotoCaptureResult>)

    private val queue = Mutex()
    internal val pending = MutableStateFlow<Pending?>(null)
    private val hosts = MutableStateFlow(0)

    /** Null when the in-app camera can be tried; else why not (no API, insecure page): use the system camera. */
    public fun unavailable(): CaptureFailure? = port.unavailable()

    /**
     * Shows the capture screen for [request] and returns how it ended. Answers
     * [PhotoCaptureResult.Fallback] without showing anything when the camera is [unavailable], or with
     * [CaptureFailure.Unsupported] when no [PhotoCaptureHost] is on screen to draw it.
     */
    public suspend fun capturePhoto(request: PhotoRequest = PhotoRequest()): PhotoCaptureResult {
        port.unavailable()?.let { return PhotoCaptureResult.Fallback(it) }
        if (hosts.value == 0) return PhotoCaptureResult.Fallback(CaptureFailure.Unsupported)
        return queue.withLock {
            val p = Pending(request, CompletableDeferred())
            pending.value = p
            try {
                p.done.await()
            } finally {
                pending.compareAndSet(p, null)
            }
        }
    }

    internal fun attach(): AutoCloseable {
        hosts.update { it + 1 }
        return AutoCloseable { hosts.update { it - 1 } }
    }

    @Composable
    internal fun Screen(p: Pending) {
        PhotoCaptureScreen(onResult = { p.done.complete(it) }, request = p.request, port = port, memory = memory)
    }
}

/** Draws [capture]'s screen while a [PhotoCapture.capturePhoto] runs. Place it once, inside the theme. */
@Composable
public fun PhotoCaptureHost(capture: PhotoCapture) {
    DisposableEffect(capture) {
        val host = capture.attach()
        onDispose { host.close() }
    }
    val p by capture.pending.collectAsState()
    p?.let { current -> key(current) { capture.Screen(current) } }
}

/**
 * The in-app camera as a launcher, for composables: returns the function a camera button calls. The
 * screen is drawn here (a full-window overlay) while open; [onResult] receives the outcome once. When the
 * camera is unavailable the launcher answers [PhotoCaptureResult.Fallback] synchronously, inside the
 * button's own click, so the caller can open the system camera in the same gesture (browsers open a
 * file input only from one). [promptStore]: the permissions layer's store the camera's answer is written to
 * ([CaptureSession]).
 */
@Composable
public fun rememberCaptureScreen(
    request: PhotoRequest = PhotoRequest(),
    port: CameraPort = remember { platformCameraPort() },
    memory: CameraMemory = CameraMemory.InPage,
    promptStore: PermissionPromptStore? = null,
    onResult: (PhotoCaptureResult) -> Unit,
): () -> Unit {
    var open by remember { mutableStateOf(false) }
    val latest by rememberUpdatedState(onResult)
    if (open) {
        PhotoCaptureScreen(
            onResult = {
                open = false
                latest(it)
            },
            request = request,
            port = port,
            memory = memory,
            promptStore = promptStore,
        )
    }
    return remember(port) {
        {
            val reason = port.unavailable()
            if (reason != null) latest(PhotoCaptureResult.Fallback(reason)) else open = true
        }
    }
}
