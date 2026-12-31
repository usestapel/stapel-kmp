package stapel.audio.platform

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import org.khronos.webgl.toInt8Array
import stapel.audio.AudioFailure
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.audio.engine.AudioFocus
import stapel.audio.engine.PlayerEngine
import stapel.audio.engine.PlayerEngineEvents
import stapel.audio.engine.PlayerEngineFactory
import stapel.audio.engine.PlayerEngineOpen
import stapel.audio.engine.RecorderEngine
import stapel.runtime.PlatformContext
import kotlin.js.Promise
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

// --- storage: the origin-private file system ---------------------------------------------------------

/** The page's storages, one pair per page: `stapel-audio/recordings` and `stapel-audio/downloads`. */
private val pageStorages: AudioStorages by lazy {
    if (opfsAvailable()) {
        AudioStorages(OpfsAudioStorage("$OPFS_ROOT/recordings"), OpfsAudioStorage("$OPFS_ROOT/downloads"))
    } else {
        AudioStorages(AudioStorage.memory("$OPFS_ROOT/recordings"), AudioStorage.memory("$OPFS_ROOT/downloads"))
    }
}

/**
 * The browser: the origin-private file system (`navigator.storage.getDirectory()`), so recordings and
 * downloads survive a reload; in memory where the page has none (an insecure context, an old browser).
 */
public actual fun audioStorages(platform: PlatformContext): AudioStorages = pageStorages

private const val OPFS_ROOT = "stapel-audio"

/**
 * [AudioStorage] in the origin-private file system: a handle is the item's path below the OPFS root
 * (`stapel-audio/recordings/voice-<id>.webm`), so any instance reads any handle, as file paths do.
 */
internal class OpfsAudioStorage(private val directory: String) : AudioStorage {
    override suspend fun create(name: String): AudioHandle = AudioHandle("$directory/$name")

    override suspend fun located(handle: AudioHandle): AudioHandle = handle

    override suspend fun write(handle: AudioHandle, bytes: ByteArray): Boolean =
        quietly(false) { opfsWrite(handle.id, bytes.toInt8Array()).await<JsBoolean>().toBoolean() }

    override suspend fun length(handle: AudioHandle): Long =
        quietly(-1L) { opfsLength(handle.id).await<JsNumber>().toDouble().toLong() }

    override suspend fun opener(handle: AudioHandle): (() -> RawSource)? {
        val bytes = quietly(null) { opfsRead(handle.id).await<Int8Array?>()?.toByteArray() } ?: return null
        return { Buffer().apply { write(bytes) } }
    }

    override suspend fun delete(handle: AudioHandle): Boolean =
        quietly(false) { opfsDelete(handle.id).await<JsBoolean>().toBoolean() }

    override suspend fun clear() {
        quietly(Unit) { opfsClear(directory).await<JsAny?>() }
    }

    override fun folder(name: String): AudioStorage = OpfsAudioStorage("$directory/$name")

    override suspend fun items(): List<AudioHandle>? = names("file")?.map { AudioHandle("$directory/$it") }

    override suspend fun folders(): List<String>? = names("directory")

    private suspend fun names(kind: String): List<String>? = quietly(null) {
        opfsList(directory, kind).await<JsString>().toString().split('/').filter { it.isNotEmpty() }
    }
}

/** [block], or [fallback] when the browser rejected (a quota, a locked file): a storage never throws. */
private suspend fun <T> quietly(fallback: T, block: suspend () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    fallback
}

/** Walks to the directory of a path's file; `create` makes missing directories. */
private const val WALK = """async (path, create) => {
    const parts = path.split('/').filter((p) => p);
    const name = parts.pop();
    let dir = await navigator.storage.getDirectory();
    for (const p of parts) dir = await dir.getDirectoryHandle(p, { create: create });
    return { dir: dir, name: name };
}"""

private const val MISSING = "(e) => e && (e.name === 'NotFoundError' || e.name === 'TypeMismatchError')"

@JsFun("() => !!(typeof navigator !== 'undefined' && navigator.storage && navigator.storage.getDirectory && globalThis.isSecureContext)")
private external fun opfsAvailable(): Boolean

@JsFun(
    """(path, bytes) => (async () => {
        const at = await ($WALK)(path, true);
        const file = await at.dir.getFileHandle(at.name, { create: true });
        const out = await file.createWritable();
        await out.write(bytes);
        await out.close();
        return true;
    })()""",
)
private external fun opfsWrite(path: String, bytes: Int8Array): Promise<JsBoolean>

@JsFun(
    """(path) => (async () => {
        try {
            const at = await ($WALK)(path, false);
            return (await (await at.dir.getFileHandle(at.name)).getFile()).size;
        } catch (e) { if (($MISSING)(e)) return -1; throw e; }
    })()""",
)
private external fun opfsLength(path: String): Promise<JsNumber>

@JsFun(
    """(path) => (async () => {
        try {
            const at = await ($WALK)(path, false);
            const file = await (await at.dir.getFileHandle(at.name)).getFile();
            return new Int8Array(await file.arrayBuffer());
        } catch (e) { if (($MISSING)(e)) return null; throw e; }
    })()""",
)
private external fun opfsRead(path: String): Promise<Int8Array?>

@JsFun(
    """(path) => (async () => {
        try {
            const at = await ($WALK)(path, false);
            await at.dir.removeEntry(at.name);
        } catch (e) { if (!($MISSING)(e)) throw e; }
        return true;
    })()""",
)
private external fun opfsDelete(path: String): Promise<JsBoolean>

@JsFun(
    """(path) => (async () => {
        let dir;
        try {
            dir = await navigator.storage.getDirectory();
            for (const p of path.split('/').filter((p) => p)) dir = await dir.getDirectoryHandle(p);
        } catch (e) { if (($MISSING)(e)) return null; throw e; }
        const names = [];
        for await (const name of dir.keys()) names.push(name);
        for (const name of names) await dir.removeEntry(name, { recursive: true });
        return null;
    })()""",
)
private external fun opfsClear(path: String): Promise<JsAny?>

/** The names of the entries of [kind] in a directory, joined by `/` (no name has one). */
@JsFun(
    """(path, kind) => (async () => {
        let dir;
        try {
            dir = await navigator.storage.getDirectory();
            for (const p of path.split('/').filter((p) => p)) dir = await dir.getDirectoryHandle(p);
        } catch (e) { if (($MISSING)(e)) return ''; throw e; }
        const names = [];
        for await (const [name, entry] of dir.entries()) if (entry.kind === kind) names.push(name);
        return names.join('/');
    })()""",
)
private external fun opfsList(path: String, kind: String): Promise<JsString>

// --- focus: a page has no shared audio session -------------------------------------------------------

// Leaving the page (visibilitychange) ends a recording and pauses playback through the coordinator's
// lifecycle rule; there is no other audio user to yield to.
internal actual fun platformAudioFocus(platform: PlatformContext): AudioFocus = AudioFocus.Always

// --- recording: MediaRecorder, the level from a Web Audio AnalyserNode -------------------------------

internal actual fun platformRecorderEngine(platform: PlatformContext): RecorderEngine =
    MediaRecorderEngine(audioStorages(platform).recordings, negotiatedRecordingType())

/** The container the browser records into, by preference: AAC in MP4 (every client plays it), then Opus. */
internal fun negotiatedRecordingType(): String = recordingType(RECORDING_CANDIDATES)

/** What [mime] is as a stored format. */
internal fun formatOf(mime: String): AudioFileFormat = when {
    mime.startsWith("audio/mp4") -> AudioFileFormat.M4aAac
    mime.startsWith("audio/ogg") -> AudioFileFormat.OggOpus
    else -> AudioFileFormat.WebmOpus
}

/**
 * Only AAC is taken from MP4 (`mp4a.40.2` named): Chromium's MP4 muxer writes Opus into MP4 when asked
 * for plain `audio/mp4`, which no Apple player opens.
 */
private const val RECORDING_CANDIDATES = "audio/mp4;codecs=mp4a.40.2,audio/webm;codecs=opus,audio/ogg;codecs=opus,audio/webm"

/**
 * The browser's microphone: `getUserMedia` (the permission is asked by the permissions layer first),
 * `MediaRecorder` in the negotiated [mimeType] collecting chunks every 250 ms, and an `AnalyserNode` on
 * the same stream whose peak is the level. [stop] assembles the chunks and writes them into [storage]
 * under the target the recorder created.
 */
internal class MediaRecorderEngine(private val storage: AudioStorage, private val mimeType: String) : RecorderEngine {
    override val format: AudioFileFormat = formatOf(mimeType)
    private var session: JsAny? = null
    private var target: AudioHandle? = null

    override suspend fun start(target: AudioHandle): AudioFailure? {
        if (mimeType.isEmpty()) return AudioFailure.Unsupported("this browser has no MediaRecorder for audio")
        val opened = try {
            recordStart(mimeType).await<JsAny>()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return AudioFailure.Platform(e.message ?: "MediaRecorder could not start")
        }
        val error = startError(opened)
        if (error != null) {
            return when (error) {
                "NotFoundError", "OverconstrainedError" -> AudioFailure.NoInput
                "NotReadableError", "AbortError" -> AudioFailure.Busy
                "NotSupportedError" -> AudioFailure.Unsupported(startMessage(opened))
                else -> AudioFailure.Platform("$error: ${startMessage(opened)}")
            }
        }
        session = opened
        this.target = target
        return null
    }

    override fun level(): Float = session?.let { recordLevel(it).toFloat() } ?: 0f

    override suspend fun stop(): Boolean {
        val s = session ?: return false
        val handle = target ?: return false
        session = null
        target = null
        val bytes = try {
            recordStop(s).await<Int8Array?>()?.toByteArray()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
        return bytes != null && bytes.isNotEmpty() && storage.write(handle, bytes)
    }

    override suspend fun abort() {
        session?.let { recordAbort(it) }
        session = null
        target = null
    }
}

@JsFun(
    """(list) => {
        if (typeof MediaRecorder === 'undefined' || typeof MediaRecorder.isTypeSupported !== 'function') return '';
        return list.split(',').find((t) => MediaRecorder.isTypeSupported(t)) || '';
    }""",
)
private external fun recordingType(candidates: String): String

@JsFun(
    """(mime) => {
        const devices = typeof navigator !== 'undefined' ? navigator.mediaDevices : undefined;
        if (!devices || typeof devices.getUserMedia !== 'function') {
            return Promise.resolve({ error: 'NotSupportedError', message: 'no getUserMedia in this page' });
        }
        return devices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true } }).then((stream) => {
            let ctx;
            try {
                const Ctx = globalThis.AudioContext || globalThis.webkitAudioContext;
                ctx = new Ctx();
                if (ctx.state === 'suspended' && ctx.resume) ctx.resume();
                const analyser = ctx.createAnalyser();
                analyser.fftSize = 2048;
                ctx.createMediaStreamSource(stream).connect(analyser);
                const rec = new MediaRecorder(stream, { mimeType: mime });
                const chunks = [];
                rec.ondataavailable = (e) => { if (e.data && e.data.size) chunks.push(e.data); };
                rec.start(250);
                return { stream: stream, ctx: ctx, analyser: analyser, rec: rec, chunks: chunks,
                    buf: new Float32Array(analyser.fftSize), type: rec.mimeType || mime };
            } catch (e) {
                // Nobody gets the stream: the microphone does not stay on.
                stream.getTracks().forEach((t) => t.stop());
                if (ctx && ctx.state !== 'closed') ctx.close();
                throw e;
            }
        }, (e) => ({ error: (e && e.name) || 'Error', message: String((e && e.message) || e) }));
    }""",
)
private external fun recordStart(mime: String): Promise<JsAny>

@JsFun("(s) => s.error === undefined ? null : s.error")
private external fun startError(session: JsAny): String?

@JsFun("(s) => s.message || ''")
private external fun startMessage(session: JsAny): String

@JsFun(
    """(s) => {
        s.analyser.getFloatTimeDomainData(s.buf);
        let peak = 0;
        for (let i = 0; i < s.buf.length; i++) { const v = Math.abs(s.buf[i]); if (v > peak) peak = v; }
        return Math.min(1, peak);
    }""",
)
private external fun recordLevel(session: JsAny): Double

@JsFun(
    """(s) => new Promise((resolve) => {
        let done = false;
        const release = () => { s.stream.getTracks().forEach((t) => t.stop()); if (s.ctx.state !== 'closed') s.ctx.close(); };
        const finish = () => {
            if (done) return; done = true;
            release();
            if (!s.chunks.length) return resolve(null);
            new Blob(s.chunks, { type: s.type }).arrayBuffer().then((b) => resolve(new Int8Array(b)), () => resolve(null));
        };
        if (s.rec.state === 'inactive') return finish();
        s.rec.onstop = finish;
        s.rec.onerror = () => { if (!done) { done = true; release(); resolve(null); } };
        s.rec.stop();
    })""",
)
private external fun recordStop(session: JsAny): Promise<Int8Array?>

@JsFun(
    """(s) => {
        s.rec.ondataavailable = null; s.rec.onstop = null;
        if (s.rec.state !== 'inactive') s.rec.stop();
        s.stream.getTracks().forEach((t) => t.stop());
        if (s.ctx.state !== 'closed') s.ctx.close();
    }""",
)
private external fun recordAbort(session: JsAny)

// --- playback: an HTMLAudioElement over a blob of the stored bytes ------------------------------------

internal actual fun platformPlayerEngines(platform: PlatformContext): PlayerEngineFactory =
    AudioElementEngines(audioStorages(platform).let { listOf(it.recordings, it.downloads) })

/**
 * Plays stored items through an `<audio>` element: the bytes are read from the first of [storages] that
 * holds the handle and given to the element as a `blob:` URL. Seek is `currentTime`, speed is
 * `playbackRate` (pitch kept). A recording `MediaRecorder` wrote as WebM carries no duration; the engine
 * seeks past the end once so the browser computes it.
 */
internal class AudioElementEngines(private val storages: List<AudioStorage>) : PlayerEngineFactory {
    override val speedSupported: Boolean get() = true

    override suspend fun open(handle: AudioHandle, events: PlayerEngineEvents): PlayerEngineOpen {
        val open = storages.firstNotNullOfOrNull { it.opener(handle) }
            ?: return PlayerEngineOpen.Failed(AudioFailure.Io("nothing stored at ${handle.id}"))
        val bytes = open().buffered().use { it.readByteArray() }
        val element = try {
            audioOpen(bytes.toInt8Array(), mimeOfName(handle.name)).await<JsAny>()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return PlayerEngineOpen.Failed(AudioFailure.Platform(e.message ?: "the audio element failed"))
        }
        openError(element)?.let { return PlayerEngineOpen.Failed(AudioFailure.Unsupported(it)) }
        audioListen(element) { failed -> if (failed) events.failed(AudioFailure.Platform("the browser stopped playing")) else events.completed() }
        return PlayerEngineOpen.Opened(AudioElementEngine(element))
    }
}

private class AudioElementEngine(private val element: JsAny) : PlayerEngine {
    override val duration: Duration? = audioDuration(element).takeIf { it >= 0 }?.milliseconds

    override val position: Duration get() = audioPosition(element).milliseconds

    override fun play() = audioPlay(element)

    override fun pause() = audioPause(element)

    override fun seekTo(position: Duration) = audioSeek(element, position.inWholeMilliseconds.toDouble())

    override fun setSpeed(factor: Float): Boolean {
        audioRate(element, factor.toDouble())
        return true
    }

    override fun release() = audioRelease(element)
}

/** The media type of a stored item by its extension (the element sniffs when it is wrong). */
internal fun mimeOfName(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "m4a", "mp4", "aac" -> "audio/mp4"
    "webm" -> "audio/webm"
    "ogg", "oga", "opus" -> "audio/ogg"
    "wav" -> "audio/wav"
    "mp3" -> "audio/mpeg"
    else -> ""
}

@JsFun(
    """(bytes, type) => new Promise((resolve) => {
        const url = URL.createObjectURL(new Blob([bytes], type ? { type: type } : {}));
        const a = new Audio();
        a.preload = 'auto';
        let settled = false;
        const ok = () => { if (settled) return; settled = true; a.ontimeupdate = null; a.onerror = null; resolve({ a: a, url: url }); };
        a.onerror = () => {
            if (settled) return; settled = true;
            URL.revokeObjectURL(url);
            resolve({ error: (a.error && a.error.message) || 'this browser cannot play ' + (type || 'the audio') });
        };
        a.onloadedmetadata = () => {
            if (isFinite(a.duration)) return ok();
            a.ontimeupdate = () => { if (isFinite(a.duration)) { a.currentTime = 0; ok(); } };
            a.currentTime = 1e101;
            setTimeout(() => { a.currentTime = 0; ok(); }, 3000);
        };
        a.src = url;
    })""",
)
private external fun audioOpen(bytes: Int8Array, type: String): Promise<JsAny>

@JsFun("(o) => o.error === undefined ? null : o.error")
private external fun openError(opened: JsAny): String?

@JsFun(
    """(o, cb) => {
        o.a.onended = () => cb(false);
        o.a.onerror = () => cb(true);
    }""",
)
private external fun audioListen(opened: JsAny, onEnd: (Boolean) -> Unit)

@JsFun("(o) => isFinite(o.a.duration) ? o.a.duration * 1000 : -1")
private external fun audioDuration(opened: JsAny): Double

@JsFun("(o) => (o.a.currentTime || 0) * 1000")
private external fun audioPosition(opened: JsAny): Double

@JsFun("(o) => { const p = o.a.play(); if (p && p.catch) p.catch(() => { if (o.a.onerror) o.a.onerror(); }); }")
private external fun audioPlay(opened: JsAny)

@JsFun("(o) => o.a.pause()")
private external fun audioPause(opened: JsAny)

@JsFun("(o, ms) => { o.a.currentTime = ms / 1000; }")
private external fun audioSeek(opened: JsAny, millis: Double)

@JsFun("(o, rate) => { o.a.playbackRate = rate; }")
private external fun audioRate(opened: JsAny, rate: Double)

@JsFun(
    """(o) => {
        o.a.onended = null; o.a.onerror = null;
        o.a.pause();
        o.a.removeAttribute('src');
        o.a.load();
        URL.revokeObjectURL(o.url);
    }""",
)
private external fun audioRelease(opened: JsAny)
