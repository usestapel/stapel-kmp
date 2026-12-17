package stapel.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import stapel.ui.StapelTheme
import kotlin.io.encoding.Base64

/**
 * A scripted [CameraPort] for tests, stories and screenshots: no device, deterministic pictures (a
 * colour-bar test card drawn from the theme's roles; every photo is the same small JPEG). Every knob is
 * a property a test changes between steps; every stream it opened is kept in [streams] so a test can
 * assert that none is left live.
 *
 * @param cameras the cameras it lists.
 * @param permission what [permission] answers.
 */
public class FakeCameraPort(
    public var cameras: List<CameraDevice> = listOf(BACK, FRONT),
    public var permission: CameraPermission = CameraPermission.Prompt,
) : CameraPort {
    /** What [unavailable] answers. */
    public var unavailableReason: CaptureFailure? = null

    /** When set, the next opens fail with it. */
    public var openFailure: CaptureFailure? = null

    /** When set, an open by id fails as overconstrained (the device is gone). */
    public var idGone: Boolean = false

    /** When set, opens wait for it (a prompt nobody answers, a slow camera); complete it to let them go on. */
    public var gate: CompletableDeferred<Unit>? = null

    /** What [CameraStream.awaitFirstFrame] of new streams does: true, false (ended first) or null (never). */
    public var firstFrame: Boolean? = true

    /** False: [CameraStream.grab] of new streams fails. */
    public var grabs: Boolean = true

    /** Every open asked, in order. */
    public val opens: MutableList<CameraSelector> = mutableListOf()

    /** Every stream handed out, and every stream that arrived after its open was cancelled. */
    public val streams: MutableList<FakeCameraStream> = mutableListOf()

    /** A log of opens and stops in order (`open:<selector>`, `stop:<device id>`). */
    public val log: MutableList<String> = mutableListOf()

    private val visibility = MutableStateFlow(true)

    /** Shows or hides the page. */
    public fun setVisible(visible: Boolean) {
        visibility.value = visible
    }

    /** The streams still live. */
    public val liveStreams: List<FakeCameraStream> get() = streams.filter { it.live }

    override fun unavailable(): CaptureFailure? = unavailableReason

    override suspend fun permission(): CameraPermission = permission

    override suspend fun open(selector: CameraSelector, constraints: CaptureConstraints): OpenResult {
        opens += selector
        log += "open:${describe(selector)}"
        gate?.let { g ->
            try {
                g.await()
            } catch (e: CancellationException) {
                // The browser contract: a stream that arrives after its request was cancelled is stopped at once.
                g.invokeOnCompletion { streamFor(selector, constraints).stop() }
                throw e
            }
        }
        openFailure?.let { return OpenResult.Failed(it) }
        if (selector is CameraSelector.ById && (idGone || cameras.none { it.id == selector.device.id })) {
            return OpenResult.Failed(CaptureFailure.NoCamera, overconstrained = true)
        }
        if (cameras.isEmpty()) return OpenResult.Failed(CaptureFailure.NoCamera)
        if (permission != CameraPermission.Denied) permission = CameraPermission.Granted
        return OpenResult.Opened(streamFor(selector, constraints))
    }

    private fun streamFor(selector: CameraSelector, constraints: CaptureConstraints): FakeCameraStream {
        val device = when (selector) {
            is CameraSelector.ById -> selector.device
            is CameraSelector.ByFacing -> cameras.firstOrNull { it.facing == selector.facing } ?: cameras.firstOrNull()
        }
        return FakeCameraStream(device, constraints, firstFrame, grabs, log).also { streams += it }
    }

    override suspend fun devices(): List<CameraDevice> = if (permission == CameraPermission.Granted) cameras else cameras.map { it.copy(label = "") }

    override val visible: Flow<Boolean> get() = visibility

    private fun describe(selector: CameraSelector): String = when (selector) {
        is CameraSelector.ById -> "id=${selector.device.id}"
        is CameraSelector.ByFacing -> "facing=${selector.facing.wire}"
    }

    /** Cameras the fake lists by default. */
    public companion object {
        /** A back camera. */
        public val BACK: CameraDevice = CameraDevice("fake-back", "Back Camera", CameraFacing.Back)

        /** A front camera. */
        public val FRONT: CameraDevice = CameraDevice("fake-front", "Front Camera", CameraFacing.Front)

        /** A back ultra wide camera (an iPhone lists several back lenses). */
        public val ULTRA_WIDE: CameraDevice = CameraDevice("fake-ultra-wide", "Back Ultra Wide Camera", CameraFacing.Back)

        /** The JPEG every fake photo is: a 48 × 64 colour-bar test card. */
        public val TEST_CARD_JPEG: ByteArray by lazy { Base64.decode(TEST_CARD) }
    }
}

/** A stream of [FakeCameraPort]. */
public class FakeCameraStream internal constructor(
    override val device: CameraDevice?,
    /** What the stream was opened with. */
    public val constraints: CaptureConstraints,
    private val firstFrame: Boolean?,
    private val grabs: Boolean,
    private val log: MutableList<String>,
) : CameraStream {
    private var stopped = false
    private val endings = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** How many times [stop] was called. */
    public var stops: Int = 0
        private set

    override val live: Boolean get() = !stopped

    override suspend fun awaitFirstFrame(): Boolean = when (firstFrame) {
        null -> CompletableDeferred<Boolean>().await()
        else -> firstFrame && !stopped
    }

    override val ended: Flow<Unit> get() = endings

    /** How many collectors listen to [ended] now (a test proves a restart leaves none behind). */
    public val endedCollectors: Int get() = endings.subscriptionCount.value

    /** Ends the stream as an unplugged camera would (not through [stop]). */
    public fun end() {
        stopped = true
        endings.tryEmit(Unit)
    }

    override suspend fun grab(): CapturedPhoto? {
        if (!grabs || stopped) return null
        return CapturedPhoto(FakeCameraPort.TEST_CARD_JPEG, 48, 64, device?.facing ?: CameraFacing.Unknown)
    }

    override fun stop() {
        stops++
        if (!stopped) log += "stop:${device?.id}"
        stopped = true
    }

    /** Colour bars from the theme's roles, so screenshots are the same on every run. */
    @Composable
    override fun Preview(mirrored: Boolean, hidden: Boolean, modifier: Modifier) {
        val c = StapelTheme.colors
        val bars = listOf(c.text, c.warning, c.info, c.success, c.brand, c.error, c.link)
        Column(modifier.alpha(if (hidden) 0f else 1f).graphicsLayer { scaleX = if (mirrored) -1f else 1f }) {
            Row(Modifier.fillMaxWidth().weight(3f)) {
                bars.forEach { Box(Modifier.weight(1f).fillMaxHeight().background(it)) }
            }
            Row(Modifier.fillMaxWidth().weight(1f)) {
                listOf(c.surface, c.surfaceSunken, c.textMuted, c.textSubtle).forEach { Box(Modifier.weight(1f).fillMaxSize().background(it)) }
            }
        }
    }
}

private const val TEST_CARD: String =
    "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBQYFBAYGBQYHBwYIChAKCgkJChQODwwQFxQYGBcUFhYaHSUfGhsjHBYWICwgIyYnKSopGR8tMC" +
    "0oMCUoKSj/2wBDAQcHBwoIChMKChMoGhYaKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCj/wAARCABA" +
    "ADADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhBy" +
    "JxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKT" +
    "lJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAA" +
    "AAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRom" +
    "JygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExc" +
    "bHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwD6N1H/AJB91/1yb+RrznWP+QbN+H8xXo2o/wDIPuv+uTfyNec6" +
    "x/yDZvw/mK+ZzP8A5GuE/wAUf/SkViP+RfiP8Mv/AElnF6x/x6r/AL4/ka5nUv8Aln+P9K6bWP8Aj1X/AHx/I1zOpf8ALP8AH+lfWf8AM5h6f+" +
    "2s+W4H/wCRrR/7e/8ASZGPd/6wfSsW9/4+X/D+VbV3/rB9Kxb3/j5f8P5V62Qf8jmv/hf5xP1fi/8A5F1P/EvykfaWo/8AIPuv+uTfyNec6x/y" +
    "DZvw/mK9G1H/AJB91/1yb+RrznWP+QbN+H8xX57mf/I1wn+KP/pSPkcR/wAi/Ef4Zf8ApLOL1j/j1X/fH8jXM6l/yz/H+ldNrH/Hqv8Avj+Rrm" +
    "dS/wCWf4/0r6z/AJnMPT/21ny3A/8AyNaP/b3/AKTIx7v/AFg+lYt7/wAfL/h/Ktq7/wBYPpWLe/8AHy/4fyr1sg/5HNf/AAv84n6vxf8A8i6n" +
    "/iX5SPtLUf8AkH3X/XJv5GvOdY/5Bs34fzFejaj/AMg+6/65N/I15zrH/INm/D+Yr89zP/ka4T/FH/0pHyOI/wCRfiP8Mv8A0lnF6x/x6r/vj+" +
    "RrmdS/5Z/j/Sum1j/j1X/fH8jXM6l/yz/H+lfWf8zmHp/7az5bgf8A5GtH/t7/ANJkY93/AKwfSsW9/wCPl/w/lW1d/wCsH0rFvf8Aj5f8P5V6" +
    "2Qf8jmv/AIX+cT9X4v8A+RdT/wAS/KR5jo/8Ndzo/wDDXDaP/DXc6P8Aw14Z8edzo/8ADXc6P/DXDaP/AA13Oj/w0Adxo/8ADXc6P/DXDaP/AA" +
    "13Oj/w0Af/2Q=="