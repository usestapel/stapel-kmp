@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package stapel.showcase.gallery.tools

import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.coroutines.CoroutineContext
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import stapel.showcase.Story
import stapel.showcase.StoryKind
import stapel.showcase.StoryState
import stapel.showcase.gallery.GalleryControls
import stapel.showcase.gallery.GallerySkin
import stapel.showcase.gallery.SizeChoice
import stapel.showcase.gallery.StoryFrame
import stapel.showcase.gallery.generated.DiscoveredCatalog
import stapel.tokens.ThemeMode
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/** One snapshot variant: a skin and a mode. */
data class Variant(val skin: GallerySkin, val mode: ThemeMode) {
    /** The file-name part (`material3-light`). */
    val id: String get() = "${skin.name.lowercase()}-${mode.name.lowercase()}"
}

/** The baseline matrix of every story: {Material3, Foundation} × {light, dark}. */
val SNAPSHOT_VARIANTS: List<Variant> = GallerySkin.entries.filter { it.always }.flatMap { s -> listOf(ThemeMode.Light, ThemeMode.Dark).map { Variant(s, it) } }

/** The variants of [story]: [SNAPSHOT_VARIANTS] plus light and dark of every further skin it names; an unknown name fails. */
fun variantsOf(story: Story): List<Variant> {
    val extra = story.skins.map { name ->
        requireNotNull(GallerySkin.entries.firstOrNull { it.name == name && !it.always }) { "story '${story.id}' names skin '$name', not an optional gallery skin" }
    }
    return SNAPSHOT_VARIANTS + extra.flatMap { s -> listOf(ThemeMode.Light, ThemeMode.Dark).map { Variant(s, it) } }
}

/**
 * The pinned render policy of baselines: phone frame (390 dp; a state's own `width` wins), density 1,
 * English, reduced motion, default preset, a fixed frame time, rendered until settled ([renderSettled]). Fonts are the platform's: baselines are recorded and verified on
 * macOS only (measured: Linux text rasterisation differs by ~4.6 % of pixels).
 */
fun snapshotControls(variant: Variant): GalleryControls =
    GalleryControls(skin = variant.skin, mode = stapel.showcase.gallery.ModeChoice.Light, locale = "en", size = SizeChoice.Phone, reduceMotion = true)

/** Baseline file name of [story] in [state] under [variant]. */
fun snapshotName(story: Story, state: StoryState, variant: Variant): String = "${story.id}__${state.id}__${variant.id}.png"

/** Renders [story] in [state] to PNG bytes: width from the state's frame or the controls', height from the content. */
fun renderPng(entry: DiscoveredCatalog, story: Story, state: StoryState, controls: GalleryControls, mode: ThemeMode, density: Float = 1f): ByteArray {
    val widthPx = ((state.width ?: controls.size.width).value * density).roundToInt()
    val content: @Composable () -> Unit = { StoryFrame(story, entry.catalog.environment, controls, mode, state = state) }
    val fixed = story.canvas.height
    val height = if (fixed != null && story.kind != StoryKind.Screen && story.kind != StoryKind.Flow) {
        // A fixed canvas (a story with a popup layer): the overlay cannot be measured, the canvas says the height.
        (fixed.value * density).roundToInt().coerceIn(1, MAX_HEIGHT)
    } else {
        renderSettled(widthPx, MAX_HEIGHT, density, content) { it.calculateContentSize().height.coerceIn(1, MAX_HEIGHT) }
    }
    return renderSettled(widthPx, height, density, content) { scene ->
        val image = scene.lastImage ?: error("no frame rendered for ${story.id}")
        requireNotNull(image.encodeToData(EncodedImageFormat.PNG)) { "PNG encoding failed for ${story.id}" }.bytes
    }
}

/** A scene under [RenderLoop], with the last frame it drew. */
class SettledScene(val scene: ImageComposeScene) {
    /** The last rendered frame. */
    var lastImage: org.jetbrains.skia.Image? = null

    /** The content's size. */
    fun calculateContentSize() = scene.calculateContentSize()
}

/**
 * Renders [content] until it is settled and hands the scene to [read]. Deterministic by construction:
 * every coroutine of the composition (effects, `LaunchedEffect`, the recomposer's own work) is
 * dispatched to a [FrameDispatcher] that runs only on this thread, between frames — nothing runs on
 * another thread, inside or outside a render, at a moment the load of the machine decides. The loop:
 * frame 0 at time 0, then frames at the fixed frame time; before each frame the queued work runs to
 * completion (delays that are due at the frame time included) and pending snapshot writes are
 * applied; it stops once a frame leaves no invalidation and no queued work, or after [MAX_FRAMES]
 * frames (an animation that never ends stays at the fixed frame time, so the extra frames draw the
 * same picture). "An effect has not run yet" is therefore not an outcome.
 */
fun <T> renderSettled(widthPx: Int, heightPx: Int, density: Float, content: @Composable () -> Unit, read: (SettledScene) -> T): T =
    onUiThread { renderSettledHere(widthPx, heightPx, density, content, read) }

/**
 * Runs [block] on the AWT event thread, the desktop's main thread (lifecycle owners of a navigation
 * host refuse any other); the whole render loop runs there, so nothing else on that thread interleaves.
 */
private fun <T> onUiThread(block: () -> T): T {
    if (java.awt.EventQueue.isDispatchThread()) return block()
    var result: T? = null
    try {
        java.awt.EventQueue.invokeAndWait { result = block() }
    } catch (e: java.lang.reflect.InvocationTargetException) {
        throw e.cause ?: e
    }
    @Suppress("UNCHECKED_CAST")
    return result as T
}

private fun <T> renderSettledHere(widthPx: Int, heightPx: Int, density: Float, content: @Composable () -> Unit, read: (SettledScene) -> T): T {
    val dispatcher = FrameDispatcher()
    val scene = ImageComposeScene(widthPx, heightPx, Density(density), coroutineContext = dispatcher, content = content)
    val settled = SettledScene(scene)
    try {
        settled.lastImage = scene.render(0)
        dispatcher.runUntilIdle(0)
        var frames = 1
        while (true) {
            settled.lastImage = scene.render(FRAME_TIME_NANOS)
            frames++
            dispatcher.runUntilIdle(FRAME_TIME_NANOS)
            Snapshot.sendApplyNotifications()
            dispatcher.runUntilIdle(FRAME_TIME_NANOS)
            if (!scene.hasInvalidations() && dispatcher.idle(FRAME_TIME_NANOS)) break
            if (frames >= MAX_FRAMES) break
        }
        return read(settled)
    } finally {
        scene.close()
    }
}

/**
 * A dispatcher that never runs anything on its own: work is queued and run by [runUntilIdle] on the
 * caller's thread. Delays use the virtual time the caller passes (the frame time), never the wall
 * clock, so `delay(…)` resolves by the frame time, not by how fast the machine is.
 */
@OptIn(InternalCoroutinesApi::class, ExperimentalCoroutinesApi::class)
class FrameDispatcher : CoroutineDispatcher(), Delay {
    private val lock = Any()
    private val queue = ArrayDeque<Runnable>()
    private val timed = java.util.PriorityQueue<Timed>(compareBy<Timed>({ it.at }, { it.seq }))
    private var seq = 0L
    private var now = 0L

    private class Timed(val at: Long, val seq: Long, val block: Runnable) {
        @Volatile var cancelled = false
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        synchronized(lock) { queue.addLast(block) }
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        val task = schedule(timeMillis, Runnable { with(continuation) { resumeUndispatched(Unit) } })
        continuation.invokeOnCancellation { task.cancelled = true }
    }

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
        val task = schedule(timeMillis, block)
        return DisposableHandle { task.cancelled = true }
    }

    private fun schedule(timeMillis: Long, block: Runnable): Timed = synchronized(lock) {
        Timed(now + timeMillis.coerceAtLeast(0) * 1_000_000L, seq++, block).also { timed += it }
    }

    /** True when nothing is queued and no delay is due by [timeNanos]. */
    fun idle(timeNanos: Long): Boolean = synchronized(lock) {
        queue.isEmpty() && timed.none { !it.cancelled && it.at <= timeNanos }
    }

    /** Moves the virtual time to [timeNanos] and runs every queued and due task, including what they queue. */
    fun runUntilIdle(timeNanos: Long) {
        var steps = 0
        while (true) {
            val next: Runnable = synchronized(lock) {
                if (timeNanos > now) now = timeNanos
                while (timed.isNotEmpty() && timed.peek().at <= now) {
                    val t = timed.poll()
                    if (!t.cancelled) queue.addLast(t.block)
                }
                queue.removeFirstOrNull()
            } ?: return
            next.run()
            check(++steps < MAX_TASKS) { "the composition keeps scheduling work ($MAX_TASKS tasks without settling)" }
        }
    }
}

/** Frames rendered at most per picture (the first at time 0 included). */
private const val MAX_FRAMES = 20

/** Tasks run at most between two frames before the picture is declared unsettleable. */
private const val MAX_TASKS = 100_000

private const val MAX_HEIGHT = 4000
private const val FRAME_TIME_NANOS = 1_000_000_000L

/** Decodes PNG bytes. */
fun decode(png: ByteArray): BufferedImage = ImageIO.read(ByteArrayInputStream(png))

/** Number of differing pixels, or -1 when the sizes differ. */
fun pixelDifference(a: BufferedImage, b: BufferedImage): Int {
    if (a.width != b.width || a.height != b.height) return -1
    val pa = a.getRGB(0, 0, a.width, a.height, null, 0, a.width)
    val pb = b.getRGB(0, 0, b.width, b.height, null, 0, b.width)
    return pa.indices.count { pa[it] != pb[it] }
}

/** Red where [a] and [b] differ, a faded [a] elsewhere (same size required). */
fun diffImage(a: BufferedImage, b: BufferedImage): BufferedImage {
    val out = BufferedImage(a.width, a.height, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until a.height) for (x in 0 until a.width) {
        val pa = a.getRGB(x, y)
        out.setRGB(x, y, if (pa != b.getRGB(x, y)) 0xFFFF0000.toInt() else (pa and 0x00FFFFFF) or 0x40000000)
    }
    return out
}

/** Every expected baseline of [entry]: file name → (story, state, variant). */
fun expectedSnapshots(entry: DiscoveredCatalog): Map<String, Triple<Story, StoryState, Variant>> =
    entry.catalog.stories.flatMap { story ->
        story.states.flatMap { state -> variantsOf(story).map { v -> snapshotName(story, state, v) to Triple(story, state, v) } }
    }.toMap()

/** Writes the baselines of [entry] under `<root>/<dir>/snapshots`; unchanged pixels keep the old file; stale files go. Returns (written, unchanged, removed). */
fun record(entry: DiscoveredCatalog, root: File): Triple<Int, Int, Int> {
    val dir = File(root, "${entry.dir}/snapshots").apply { mkdirs() }
    val expected = expectedSnapshots(entry)
    var written = 0
    var unchanged = 0
    for ((name, spec) in expected) {
        val (story, state, variant) = spec
        val png = renderPng(entry, story, state, snapshotControls(variant), variant.mode)
        val file = File(dir, name)
        if (file.isFile && pixelDifference(decode(file.readBytes()), decode(png)) == 0) {
            unchanged++
        } else {
            file.writeBytes(png)
            written++
        }
    }
    val stale = dir.listFiles().orEmpty().filter { it.extension == "png" && it.name !in expected }
    stale.forEach { it.delete() }
    return Triple(written, unchanged, stale.size)
}

/** One verification failure. */
data class SnapshotProblem(val catalog: String, val file: String, val reason: String)

/**
 * Renders every expected baseline of [entry] and compares it with `<root>/<dir>/snapshots` pixel by
 * pixel. Missing, differing and orphan files are problems; actual and diff images go to [report].
 */
fun verify(entry: DiscoveredCatalog, root: File, report: File): List<SnapshotProblem> {
    val dir = File(root, "${entry.dir}/snapshots")
    val expected = expectedSnapshots(entry)
    val problems = mutableListOf<SnapshotProblem>()
    for ((name, spec) in expected) {
        val (story, state, variant) = spec
        val file = File(dir, name)
        if (!file.isFile) {
            problems += SnapshotProblem(entry.catalog.id, name, "no baseline (run ./gradlew :showcase:gallery:recordScreenshots on macOS)")
            continue
        }
        val actualPng = renderPng(entry, story, state, snapshotControls(variant), variant.mode)
        val expectedImg = decode(file.readBytes())
        val actualImg = decode(actualPng)
        val diff = pixelDifference(expectedImg, actualImg)
        if (diff != 0) {
            val out = File(report, "${entry.catalog.id}/${name.removeSuffix(".png")}").apply { mkdirs() }
            File(out, "actual.png").writeBytes(actualPng)
            file.copyTo(File(out, "expected.png"), overwrite = true)
            if (diff > 0) ImageIO.write(diffImage(expectedImg, actualImg), "png", File(out, "diff.png"))
            problems += SnapshotProblem(
                entry.catalog.id, name,
                if (diff < 0) "size ${actualImg.width}x${actualImg.height} != baseline ${expectedImg.width}x${expectedImg.height}" else "$diff pixel(s) differ",
            )
        }
    }
    dir.listFiles().orEmpty().filter { it.extension == "png" && it.name !in expected }.forEach {
        problems += SnapshotProblem(entry.catalog.id, it.name, "orphan baseline: no story/state produces it (re-record)")
    }
    return problems
}

