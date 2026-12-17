package stapel.camera

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.HtmlElementView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import org.khronos.webgl.toInt8Array
import org.w3c.dom.HTMLElement
import stapel.permissions.PermissionPromptStore
import stapel.permissions.platform.platformPermissionStore
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import kotlin.js.Promise

/** The browser's camera: [BrowserCameraPort]. */
public actual fun platformCameraPort(): CameraPort = BrowserCameraPort

/** The permissions layer's browser store: `localStorage` `stapel.permissions.state` of the page's origin. */
internal actual fun platformCameraPromptStore(): PermissionPromptStore? =
    platformPermissionStore(PlatformContext(), defaultDispatchers())

// The browser half. Rules it keeps (MODULE.md, "Browser"):
//  1. an insecure page has no `navigator.mediaDevices` at all: `insecure_context`, known before anything is asked;
//  2. getUserMedia is called synchronously inside `open`, so a gesture that calls it reaches the browser;
//  3. a stream that resolves after its request was cancelled (timeout, close) is stopped on arrival;
//  4. a grant holds for the page: after one stream the permission reads granted unless the Permissions API
//     says denied (Safari may not answer the query at all);
//  5. `<video playsinline muted autoplay>` with `srcObject` (iOS: otherwise fullscreen or no autoplay);
//  6. the photo is a canvas copy of the video at its intrinsic size (already upright for the screen's
//     orientation, never mirrored: CSS mirroring of the preview does not reach the canvas), as JPEG, so no EXIF.
@JsFun(
    """() => {
    if (globalThis.__stapelCamera) return globalThis.__stapelCamera;
    const nav = () => (typeof navigator === 'undefined' ? undefined : navigator);
    const facingOfMode = (m) => (m === 'user' ? 'front' : m === 'environment' ? 'back' : '');
    const facingOfLabel = (label) => {
        const l = (label || '').toLowerCase();
        if (/front|user|facetime|selfie|передн|фронт/.test(l)) return 'front';
        if (/back|rear|environment|world|задн|основн/.test(l)) return 'back';
        return 'unknown';
    };
    const errorCode = (e, byId) => {
        const n = e && typeof e.name === 'string' ? e.name : '';
        if (n === 'NotAllowedError' || n === 'SecurityError' || n === 'PermissionDeniedError') return 'denied';
        if (n === 'NotFoundError' || n === 'DevicesNotFoundError') return byId ? 'overconstrained' : 'no_camera';
        if (n === 'OverconstrainedError' || n === 'ConstraintNotSatisfiedError') return byId ? 'overconstrained' : 'no_camera';
        if (n === 'NotReadableError' || n === 'TrackStartError' || n === 'AbortError') return 'in_use';
        return 'error';
    };
    const camera = {
        grantedInPage: false,
        unavailable: () => {
            if (typeof isSecureContext !== 'undefined' && !isSecureContext) return 'insecure_context';
            const n = nav();
            if (!n || !n.mediaDevices || typeof n.mediaDevices.getUserMedia !== 'function') return 'unsupported';
            return '';
        },
        permission: async () => {
            let state = null;
            try {
                const p = nav().permissions;
                if (p && typeof p.query === 'function') state = (await p.query({ name: 'camera' })).state;
            } catch (e) { state = null; }
            if (state === 'denied') { camera.grantedInPage = false; return 'denied'; }
            if (state === 'granted' || camera.grantedInPage) return 'granted';
            return state === 'prompt' ? 'prompt' : 'unknown';
        },
        open: (deviceId, facing, width, height) => {
            const h = { cancelled: false, stream: null, video: null, ended: null, endedFired: false, stopped: false };
            const video = { width: { ideal: width }, height: { ideal: height } };
            if (deviceId) video.deviceId = { exact: deviceId };
            else if (facing === 'front') video.facingMode = { ideal: 'user' };
            else if (facing === 'back') video.facingMode = { ideal: 'environment' };
            let started;
            try {
                started = nav().mediaDevices.getUserMedia({ video: video, audio: false });
            } catch (e) {
                started = Promise.reject(e);
            }
            // The permissions layer's page memory (stapel-permissions-platform), when loaded: its status then
            // reads granted / denied like ours.
            const layer = () => { const p = globalThis.__stapelPermissions; return p && p.grantedInPage; };
            h.promise = started.then((stream) => {
                camera.grantedInPage = true;
                if (layer()) layer().add('camera');
                if (h.cancelled) { stream.getTracks().forEach((t) => t.stop()); return 'cancelled'; }
                h.stream = stream;
                const v = document.createElement('video');
                v.setAttribute('playsinline', '');
                v.setAttribute('webkit-playsinline', '');
                v.setAttribute('aria-hidden', 'true');
                v.muted = true;
                v.autoplay = true;
                v.playsInline = true;
                v.style.width = '100%';
                v.style.height = '100%';
                v.style.objectFit = 'cover';
                v.style.display = 'block';
                v.style.pointerEvents = 'none';
                v.srcObject = stream;
                h.video = v;
                stream.getVideoTracks().forEach((t) => {
                    t.addEventListener('ended', () => {
                        if (h.stopped || h.endedFired) return;
                        h.endedFired = true;
                        if (h.ended) h.ended();
                    });
                });
                const played = v.play();
                if (played && typeof played.catch === 'function') played.catch(() => {});
                return '';
            }, (e) => {
                const code = errorCode(e, !!deviceId);
                if (code === 'denied' && layer()) layer().delete('camera');
                return h.cancelled ? 'cancelled' : code;
            });
            return h;
        },
        cancel: (h) => { h.cancelled = true; camera.stop(h); },
        stop: (h) => {
            h.stopped = true;
            if (h.stream) h.stream.getTracks().forEach((t) => t.stop());
            if (h.video) { try { h.video.pause(); } catch (e) {} h.video.srcObject = null; }
        },
        live: (h) => !!h.stream && !h.stopped && h.stream.getVideoTracks().length > 0 &&
            h.stream.getVideoTracks().every((t) => t.readyState === 'live'),
        firstFrame: (h) => new Promise((resolve) => {
            const v = h.video;
            if (!v || h.stopped) return resolve(false);
            const ready = () => v.videoWidth > 0 && v.videoHeight > 0 && v.readyState >= 2;
            if (ready()) return resolve(true);
            let timer = null;
            const done = (ok) => {
                if (timer !== null) clearInterval(timer);
                v.removeEventListener('loadeddata', check);
                v.removeEventListener('playing', check);
                resolve(ok);
            };
            const check = () => { if (h.stopped || h.endedFired) done(false); else if (ready()) done(true); };
            v.addEventListener('loadeddata', check);
            v.addEventListener('playing', check);
            timer = setInterval(check, 50);
        }),
        device: (h) => {
            const t = h.stream && h.stream.getVideoTracks()[0];
            if (!t) return '';
            const s = typeof t.getSettings === 'function' ? t.getSettings() : {};
            const facing = facingOfMode(s.facingMode) || facingOfLabel(t.label);
            return JSON.stringify({ id: s.deviceId || '', label: t.label || '', facing: facing });
        },
        devices: async () => {
            const n = nav();
            if (!n || !n.mediaDevices || typeof n.mediaDevices.enumerateDevices !== 'function') return '[]';
            let all = [];
            try { all = await n.mediaDevices.enumerateDevices(); } catch (e) { return '[]'; }
            const list = all.filter((d) => d.kind === 'videoinput' && d.deviceId).map((d) => {
                let facing = '';
                try {
                    const caps = typeof d.getCapabilities === 'function' ? d.getCapabilities() : null;
                    if (caps && Array.isArray(caps.facingMode) && caps.facingMode.length === 1) facing = facingOfMode(caps.facingMode[0]);
                } catch (e) { facing = ''; }
                return { id: d.deviceId, label: d.label || '', facing: facing || facingOfLabel(d.label) };
            });
            return JSON.stringify(list);
        },
        grab: (h, maxEdge, quality) => new Promise((resolve) => {
            const v = h.video;
            if (!v || h.stopped || !v.videoWidth || !v.videoHeight) return resolve(null);
            const w = v.videoWidth, hh = v.videoHeight;
            const scale = Math.min(1, maxEdge / Math.max(w, hh));
            const cw = Math.max(1, Math.round(w * scale)), ch = Math.max(1, Math.round(hh * scale));
            const c = document.createElement('canvas');
            c.width = cw;
            c.height = ch;
            // A canvas holds its pixels until collected; zero-sized at once, a phone's tab does not pile them up.
            const release = () => { c.width = 0; c.height = 0; };
            h.grabCanvas = c;
            const ctx = c.getContext('2d');
            if (!ctx) { release(); return resolve(null); }
            ctx.drawImage(v, 0, 0, cw, ch);
            c.toBlob((b) => {
                release();
                if (!b) return resolve(null);
                b.arrayBuffer().then((ab) => resolve({ bytes: new Int8Array(ab), width: cw, height: ch }), () => resolve(null));
            }, 'image/jpeg', quality);
        }),
    };
    globalThis.__stapelCamera = camera;
    return camera;
}""",
)
private external fun installCamera(): JsAny

private val camera: JsAny by lazy { installCamera() }

@JsFun("(c) => c.unavailable()")
private external fun jsUnavailable(c: JsAny): String

@JsFun("(c) => c.permission()")
private external fun jsPermission(c: JsAny): Promise<JsString>

@JsFun("(c, id, facing, w, h) => c.open(id, facing, w, h)")
private external fun jsOpen(c: JsAny, deviceId: String, facing: String, width: Int, height: Int): JsAny

@JsFun("(h) => h.promise")
private external fun jsOpened(h: JsAny): Promise<JsString>

@JsFun("(c, h) => c.cancel(h)")
private external fun jsCancel(c: JsAny, h: JsAny)

@JsFun("(c, h) => c.stop(h)")
private external fun jsStop(c: JsAny, h: JsAny)

@JsFun("(c, h) => c.live(h)")
private external fun jsLive(c: JsAny, h: JsAny): Boolean

@JsFun("(c, h) => c.firstFrame(h)")
private external fun jsFirstFrame(c: JsAny, h: JsAny): Promise<JsBoolean>

@JsFun("(c, h) => c.device(h)")
private external fun jsDevice(c: JsAny, h: JsAny): String

@JsFun("(c) => c.devices()")
private external fun jsDevices(c: JsAny): Promise<JsString>

@JsFun("(c, h, maxEdge, quality) => c.grab(h, maxEdge, quality)")
private external fun jsGrab(c: JsAny, h: JsAny, maxEdge: Int, quality: Double): Promise<JsAny?>

@JsFun("(g) => g.bytes")
private external fun grabBytes(g: JsAny): Int8Array

@JsFun("(g) => g.width")
private external fun grabWidth(g: JsAny): Int

@JsFun("(g) => g.height")
private external fun grabHeight(g: JsAny): Int

@JsFun("(h) => (h.grabCanvas ? h.grabCanvas.width + 'x' + h.grabCanvas.height : '')")
private external fun jsGrabCanvasSize(h: JsAny): String

@JsFun("(h) => h.video")
private external fun jsVideo(h: JsAny): HTMLElement

@JsFun("(h, cb) => { h.ended = cb; if (h.endedFired) cb(); }")
private external fun jsOnEnded(h: JsAny, callback: () -> Unit)

@JsFun("(h) => { h.ended = null; }")
private external fun jsClearEnded(h: JsAny)

// A video moved between containers is paused by the browser (removal from a document pauses media): play again.
@JsFun(
    """(v, mirrored, hidden) => {
    v.style.transform = mirrored ? 'scaleX(-1)' : '';
    v.style.visibility = hidden ? 'hidden' : 'visible';
    if (v.paused && v.srcObject) { const p = v.play(); if (p && typeof p.catch === 'function') p.catch(() => {}); }
}""",
)
private external fun jsShow(video: HTMLElement, mirrored: Boolean, hidden: Boolean)

@JsFun(
    """(cb) => {
    if (typeof document === 'undefined') { cb(true); return () => {}; }
    const fire = () => cb(document.visibilityState !== 'hidden');
    const hide = () => cb(false);
    const show = () => fire();
    document.addEventListener('visibilitychange', fire);
    globalThis.addEventListener('pagehide', hide);
    globalThis.addEventListener('pageshow', show);
    fire();
    return () => {
        document.removeEventListener('visibilitychange', fire);
        globalThis.removeEventListener('pagehide', hide);
        globalThis.removeEventListener('pageshow', show);
    };
}""",
)
private external fun jsWatchVisibility(callback: (Boolean) -> Unit): JsAny

@JsFun("(off) => off()")
private external fun jsUnwatch(off: JsAny)

/**
 * The browser camera over `navigator.mediaDevices` (one per page: the page's grant is shared). The
 * system prompt is the browser's; the photo is a JPEG frame grab of the preview's `<video>`.
 */
public object BrowserCameraPort : CameraPort {
    override fun unavailable(): CaptureFailure? = when (jsUnavailable(camera)) {
        "insecure_context" -> CaptureFailure.InsecureContext
        "unsupported" -> CaptureFailure.Unsupported
        else -> null
    }

    override suspend fun permission(): CameraPermission = when (jsPermission(camera).await<JsString>().toString()) {
        "granted" -> CameraPermission.Granted
        "denied" -> CameraPermission.Denied
        "prompt" -> CameraPermission.Prompt
        else -> CameraPermission.Unknown
    }

    override suspend fun open(selector: CameraSelector, constraints: CaptureConstraints): OpenResult {
        unavailable()?.let { return OpenResult.Failed(it) }
        val (id, facing) = when (selector) {
            is CameraSelector.ById -> selector.device.id to ""
            is CameraSelector.ByFacing -> "" to when (selector.facing) {
                CameraFacing.Front -> "front"
                CameraFacing.Back -> "back"
                CameraFacing.Unknown -> ""
            }
        }
        // Called before the first suspension: getUserMedia runs inside the caller's gesture.
        val handle = jsOpen(camera, id, facing, constraints.idealWidth, constraints.idealHeight)
        val code = try {
            jsOpened(handle).await<JsString>().toString()
        } catch (e: CancellationException) {
            jsCancel(camera, handle)
            throw e
        } catch (e: Throwable) {
            "error"
        }
        return when (code) {
            "" -> OpenResult.Opened(BrowserCameraStream(handle, constraints))
            "denied" -> OpenResult.Failed(CaptureFailure.Denied)
            "no_camera" -> OpenResult.Failed(CaptureFailure.NoCamera)
            "overconstrained" -> OpenResult.Failed(CaptureFailure.NoCamera, overconstrained = true)
            "in_use" -> OpenResult.Failed(CaptureFailure.InUse)
            else -> OpenResult.Failed(CaptureFailure.Error)
        }
    }

    override suspend fun devices(): List<CameraDevice> = parseDevices(jsDevices(camera).await<JsString>().toString())

    override val visible: Flow<Boolean>
        get() = callbackFlow {
            val off = jsWatchVisibility { trySend(it) }
            awaitClose { jsUnwatch(off) }
        }
}

/** One `getUserMedia` stream and its `<video>`. */
internal class BrowserCameraStream(private val handle: JsAny, private val constraints: CaptureConstraints) : CameraStream {
    override val device: CameraDevice? = parseDevice(jsDevice(camera, handle))

    override val live: Boolean get() = jsLive(camera, handle)

    override suspend fun awaitFirstFrame(): Boolean = jsFirstFrame(camera, handle).await<JsBoolean>().toBoolean()

    override val ended: Flow<Unit>
        get() = callbackFlow {
            jsOnEnded(handle) { trySend(Unit) }
            awaitClose { jsClearEnded(handle) }
        }

    override suspend fun grab(): CapturedPhoto? {
        val g = try {
            jsGrab(camera, handle, constraints.maxEdge, constraints.jpegQuality).await<JsAny?>()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        } ?: return null
        val bytes = grabBytes(g).toByteArray()
        if (bytes.isEmpty()) return null
        return CapturedPhoto(bytes, grabWidth(g), grabHeight(g), device?.facing ?: CameraFacing.Unknown)
    }

    override fun stop() {
        jsStop(camera, handle)
    }

    /** The `<video>` itself, placed by Compose's HTML interop over the composable's bounds. */
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    override fun Preview(mirrored: Boolean, hidden: Boolean, modifier: Modifier) {
        HtmlElementView(
            factory = { jsVideo(handle) },
            modifier = modifier,
            update = { jsShow(it, mirrored, hidden) },
        )
    }

    /** The size of the last grab's canvas, `WxH` (tests: `0x0` once released), or empty before a grab. */
    internal val grabCanvasSize: String get() = jsGrabCanvasSize(handle)

    /** The `<video>` (tests read its state). */
    internal val element: HTMLElement get() = jsVideo(handle)
}

/** Parses the JS side's `{id,label,facing}` (empty: none). */
internal fun parseDevice(json: String): CameraDevice? {
    if (json.isBlank()) return null
    return parseDevices("[$json]").firstOrNull()
}

/** Parses the JS side's device list; tolerant: an unreadable entry is skipped. */
internal fun parseDevices(json: String): List<CameraDevice> = jsonObjects(json).mapNotNull { o ->
    val id = o["id"] ?: return@mapNotNull null
    CameraDevice(id, o["label"].orEmpty(), facingOfWire(o["facing"].orEmpty()))
}

internal fun facingOfWire(wire: String): CameraFacing = when (wire) {
    "front" -> CameraFacing.Front
    "back" -> CameraFacing.Back
    else -> CameraFacing.Unknown
}

@JsFun("(s) => { try { return JSON.parse(s); } catch (e) { return []; } }")
private external fun jsonParse(s: String): JsArray<JsAny>

@JsFun("(o, k) => (o && typeof o[k] === 'string') ? o[k] : null")
private external fun jsonString(o: JsAny, key: String): String?

private fun jsonObjects(json: String): List<Map<String, String>> {
    val array = jsonParse(json)
    return (0 until array.length).mapNotNull { i ->
        val o = array[i] ?: return@mapNotNull null
        listOf("id", "label", "facing").mapNotNull { k -> jsonString(o, k)?.let { k to it } }.toMap()
    }
}

/** Applies the preview's mirroring to [video] (tests). */
internal fun mirror(video: HTMLElement, mirrored: Boolean) = jsShow(video, mirrored, hidden = false)

@JsFun("(bytes, type) => URL.createObjectURL(new Blob([bytes], { type: type }))")
private external fun objectUrl(bytes: Int8Array, type: String): String

// The picker's own previews are blob: URLs too; the image loader reads them (stapel-image-compose).
internal actual fun previewUrlOf(photo: CapturedPhoto): String? = objectUrl(photo.bytes.toInt8Array(), photo.mimeType)
