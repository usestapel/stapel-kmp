package stapel.camera

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.decodeToImageBitmap
import stapel.permissions.PermissionPromptStore
import stapel.permissions.PromptChoice
import stapel.permissions.PromptStep
import stapel.permissions.ui.PermissionPromptDialog
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelReduceMotion
import stapel.ui.StapelButton
import stapel.ui.StapelDialog
import stapel.ui.StapelIcon
import stapel.ui.StapelIconButton
import stapel.ui.StapelIconView
import stapel.ui.StapelListItem
import stapel.ui.StapelOverlay
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.rememberTrack
import stapel.ui.skin.ButtonVariant
import stapel.ui.stapelFocusRing
import stapel.ui.tracked

/** Test tags of the capture screen (`camera.*`, one per control and per state's main node). */
public object CameraCaptureTags {
    /** The screen's root. */
    public const val SCREEN: String = "camera.screen"

    /** The live picture. */
    public const val VIEWFINDER: String = "camera.viewfinder"

    /** The white shutter. */
    public const val SHUTTER: String = "camera.shutter"

    /** The close button. */
    public const val CLOSE: String = "camera.close"

    /** The camera picker button (only with several cameras). */
    public const val SWITCH: String = "camera.switch"

    /** The picker sheet. */
    public const val PICKER: String = "camera.picker"

    /** A row of the picker: this prefix plus the camera's index in the list. */
    public const val DEVICE_PREFIX: String = "camera.device."

    /** The status line (starting, waiting for permission). */
    public const val STATUS: String = "camera.status"

    /** The photo under review. */
    public const val PHOTO: String = "camera.review.photo"

    /** "Use photo". */
    public const val USE: String = "camera.review.use"

    /** "Retake". */
    public const val RETAKE: String = "camera.review.retake"

    /** The failure panel. */
    public const val FAILURE: String = "camera.failure"

    /** "Use the system camera instead". */
    public const val FALLBACK: String = "camera.fallback.system"

    /** The empty slot beside the shutter where the video (red) button will go. */
    public const val MODE_SLOT: String = "camera.slot.mode"
}

/**
 * The capture screen's colours, from the theme's roles under the dark scheme the screen always uses
 * (a camera's chrome is dark in every app theme, so the scene's exposure reads true):
 *
 * @property backdrop around the picture and behind the bars.
 * @property onBackdrop text and icons on it.
 * @property shutter the white shutter's disc.
 * @property shutterRing the ring around it.
 * @property record the red record button's disc (the later video mode).
 */
@Immutable
public class CameraCaptureColors(
    public val backdrop: Color,
    public val onBackdrop: Color,
    public val shutter: Color,
    public val shutterRing: Color,
    public val record: Color,
) {
    /** The defaults. */
    public companion object {
        /** From the current theme's roles: backdrop `surface-sunken`, shutter and ring `text`, record `error`. */
        @Composable
        public fun fromTheme(): CameraCaptureColors {
            val c = StapelTheme.colors
            return CameraCaptureColors(backdrop = c.surfaceSunken, onBackdrop = c.text, shutter = c.text, shutterRing = c.text, record = c.error)
        }
    }
}

/**
 * The in-app camera for one photo: makes a [CaptureSession] over [port], starts it, and reports how it
 * ended through [onResult] (once, synchronously from the tap that ended it). The camera stops when the
 * screen leaves the composition, whatever happened. A camera the platform cannot offer answers
 * [PhotoCaptureResult.Fallback] at once, before anything is drawn. [promptStore]: the permissions layer's store
 * the camera's answer is written to ([CaptureSession]).
 */
@Composable
public fun PhotoCaptureScreen(
    onResult: (PhotoCaptureResult) -> Unit,
    modifier: Modifier = Modifier,
    request: PhotoRequest = PhotoRequest(),
    port: CameraPort = remember { platformCameraPort() },
    memory: CameraMemory = CameraMemory.InPage,
    promptStore: PermissionPromptStore? = null,
) {
    val scope = rememberCoroutineScope()
    val analytics = LocalStapelAnalytics.current
    val latest by rememberUpdatedState(onResult)
    val session = remember(port, request) { CaptureSession(port, request, scope, memory, analytics, promptStore) { latest(it) } }
    DisposableEffect(session) {
        session.start()
        onDispose { session.close() }
    }
    CameraCaptureScreen(session, modifier)
}

/**
 * The capture screen over a running [session], full window (a `StapelOverlay`: above the app's chrome
 * under a window host; platform back closes it and stops the camera).
 *
 * Layout: a top bar (close; the camera picker when there are several cameras), the picture, and a
 * bottom bar (the white shutter, centred; beside it the slot the red video button will take). The
 * picture is a platform view (an HTML `<video>` in the browser) that Compose cannot draw over, so no
 * control overlaps it; anything that must cover it (the picker, the photo under review) hides it.
 * Keyboard: Space or Enter takes the photo, Esc closes.
 */
@Composable
public fun CameraCaptureScreen(session: CaptureSession, modifier: Modifier = Modifier) {
    val track = rememberTrack()
    StapelOverlay(onBack = {
        if (!session.finished) track(CameraEvents.Cancelled.with("via" to "back"))
        session.cancel()
    }) {
        DarkScheme { CaptureContent(session, modifier) }
    }
}

/** The screen's own dark scheme over the app's skin, tokens, icons and layout. */
@Composable
private fun DarkScheme(content: @Composable () -> Unit) {
    StapelTheme(
        skin = StapelTheme.skin,
        tokens = StapelTheme.tokens,
        mode = ThemeMode.Dark,
        icons = StapelTheme.icons,
        layout = StapelTheme.layout,
        reduceMotion = LocalStapelReduceMotion.current,
        content = content,
    )
}

@Composable
private fun CaptureContent(session: CaptureSession, modifier: Modifier) {
    val state by session.state.collectAsState()
    val colors = CameraCaptureColors.fromTheme()
    var pickerOpen by remember { mutableStateOf(false) }
    val track = rememberTrack()
    val focus = remember { FocusRequester() }
    val screenName = cameraString(CameraStrings.Screen)
    val live = liveOf(state)
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(
        modifier
            .fillMaxSize()
            .background(colors.backdrop)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .semantics { paneTitle = screenName }
            .testTag(CameraCaptureTags.SCREEN)
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.Spacebar, Key.Enter, Key.NumPadEnter -> if (session.state.value is CaptureState.Live) {
                        track(CameraEvents.ShotTaken.with("via" to "key"))
                        session.shoot()
                        true
                    } else {
                        false
                    }
                    Key.Escape -> {
                        if (!session.finished) track(CameraEvents.Cancelled.with("via" to "key"))
                        session.cancel()
                        true
                    }
                    else -> false
                }
            },
    ) {
        TopBar(session, state, onPicker = { pickerOpen = true })
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val stream = streamOf(state)
            if (stream != null) {
                val viewfinder = cameraString(CameraStrings.Viewfinder)
                key(stream) {
                    stream.Preview(
                        mirrored = live?.mirrored ?: false,
                        hidden = state is CaptureState.Preview || pickerOpen,
                        modifier = Modifier.fillMaxSize().semantics { contentDescription = viewfinder }.testTag(CameraCaptureTags.VIEWFINDER),
                    )
                }
            }
            when (val s = state) {
                is CaptureState.Preview -> PhotoView(s.photo)
                is CaptureState.Failed -> FailurePanel(session, s.reason, colors)
                else -> Unit
            }
        }
        BottomBar(session, state, colors)
    }
    if (state == CaptureState.Explaining) {
        PermissionPromptDialog(session.request.scenario, PromptStep.Ask) { choice ->
            when {
                choice == PromptChoice.Primary -> session.proceed()
                // "Not now" is not "no photo": the system camera opens inside this tap when there is one.
                choice == PromptChoice.Secondary && session.request.systemCameraOnDecline -> {
                    track(CameraEvents.FallbackChosen.with("reason" to "rationale"))
                    session.declineRationale()
                }
                else -> {
                    track(CameraEvents.Cancelled.with("via" to "rationale"))
                    session.cancel()
                }
            }
        }
    }
    val current = state as? CaptureState.Live
    LaunchedEffect(current == null) { if (current == null) pickerOpen = false }
    if (pickerOpen && current != null) {
        CameraPicker(current, onDismiss = { pickerOpen = false }) { device ->
            pickerOpen = false
            session.switchTo(device)
        }
    }
}

@Composable
private fun TopBar(session: CaptureSession, state: CaptureState, onPicker: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        StapelIconButton(
            icon = StapelIcon("close"),
            contentDescription = cameraString(CameraStrings.Close),
            onClick = { session.cancel() },
            testTag = CameraCaptureTags.CLOSE,
            event = CameraEvents.Cancelled.with("via" to "button"),
        )
        Spacer(Modifier.weight(1f))
        val live = state as? CaptureState.Live
        if (live != null && live.canSwitch) {
            StapelIconButton(
                icon = StapelIcon("camera"),
                contentDescription = cameraString(CameraStrings.SwitchCamera),
                onClick = onPicker,
                testTag = CameraCaptureTags.SWITCH,
                event = CameraEvents.PickerOpened.with("count" to live.devices.size.toString()),
            )
        }
    }
}

@Composable
private fun BottomBar(session: CaptureSession, state: CaptureState, colors: CameraCaptureColors) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val status = when (state) {
            CaptureState.Requesting -> cameraString(CameraStrings.Requesting)
            is CaptureState.Starting, CaptureState.Paused -> cameraString(CameraStrings.Starting)
            else -> null
        }
        Box(Modifier.height(24.dp), contentAlignment = Alignment.Center) {
            if (status != null) {
                StapelText(
                    status,
                    color = colors.onBackdrop,
                    style = StapelTheme.type.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(CameraCaptureTags.STATUS),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(SHUTTER_SIZE), contentAlignment = Alignment.Center) {
            when (state) {
                is CaptureState.Preview -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    StapelButton(
                        label = cameraString(CameraStrings.Retake),
                        onClick = { session.retake() },
                        variant = ButtonVariant.Secondary,
                        testTag = CameraCaptureTags.RETAKE,
                        event = CameraEvents.Retaken,
                    )
                    StapelButton(
                        label = cameraString(CameraStrings.UsePhoto),
                        onClick = { session.use() },
                        testTag = CameraCaptureTags.USE,
                        event = CameraEvents.Used,
                    )
                }
                is CaptureState.Failed -> Unit
                else -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    // The video mode's red button goes here; empty in photo mode.
                    Box(Modifier.weight(1f).testTag(CameraCaptureTags.MODE_SLOT))
                    Shutter(enabled = state is CaptureState.Live, colors = colors) { session.shoot() }
                    Box(Modifier.weight(1f))
                }
            }
        }
    }
}

/** The white shutter: a disc inside a ring, 76 dp, the disc shrinking while pressed (still under reduce motion). */
@Composable
private fun Shutter(enabled: Boolean, colors: CameraCaptureColors, onShoot: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val still = LocalStapelReduceMotion.current
    val label = cameraString(CameraStrings.Shutter)
    val disc = if (pressed && !still) 56.dp else 62.dp
    Box(
        Modifier
            .size(SHUTTER_SIZE)
            .stapelFocusRing(interaction, CircleShape)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = label,
                onClick = tracked(CameraEvents.ShotTaken.with("via" to "button"), onShoot),
            )
            .semantics { contentDescription = label }
            .testTag(CameraCaptureTags.SHUTTER),
        contentAlignment = Alignment.Center,
    ) {
        val alpha = if (enabled) 1f else DISABLED_ALPHA
        Box(Modifier.size(SHUTTER_SIZE).border(4.dp, colors.shutterRing.copy(alpha = alpha), CircleShape))
        Box(Modifier.size(disc).clip(CircleShape).background(colors.shutter.copy(alpha = alpha)))
    }
}

@Composable
private fun PhotoView(photo: CapturedPhoto) {
    val bitmap: ImageBitmap? = remember(photo) { decode(photo.bytes) }
    val name = cameraString(CameraStrings.PhotoTaken)
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = name,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().testTag(CameraCaptureTags.PHOTO),
        )
    } else {
        Box(Modifier.fillMaxSize().semantics { contentDescription = name }.testTag(CameraCaptureTags.PHOTO))
    }
}

private fun decode(bytes: ByteArray): ImageBitmap? = try {
    bytes.decodeToImageBitmap()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

@Composable
private fun FailurePanel(session: CaptureSession, reason: CaptureFailure, colors: CameraCaptureColors) {
    Column(
        Modifier.widthIn(max = 480.dp).padding(24.dp).testTag(CameraCaptureTags.FAILURE),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StapelIconView(StapelIcon("alert-circle"), contentDescription = null, size = 40.dp, tint = colors.onBackdrop)
        StapelText(
            cameraString(CameraStrings.failureTitle(reason)),
            style = StapelTheme.type.title,
            color = colors.onBackdrop,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        StapelText(cameraString(CameraStrings.failureText(reason)), color = StapelTheme.colors.textMuted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        StapelButton(
            label = cameraString(CameraStrings.UseSystemCamera),
            onClick = { session.useSystemCamera() },
            testTag = CameraCaptureTags.FALLBACK,
            event = CameraEvents.FallbackChosen.with("reason" to reason.wire),
        )
    }
}

/** The camera list: a sheet on a phone, a modal elsewhere; labels as the platform gives them. */
@Composable
private fun CameraPicker(live: CaptureState.Live, onDismiss: () -> Unit, onPick: (CameraDevice) -> Unit) {
    StapelDialog(onDismiss = onDismiss, title = cameraString(CameraStrings.PickerTitle), testTag = CameraCaptureTags.PICKER) {
        Column(Modifier.fillMaxWidth()) {
            val count = live.devices.size.toString()
            live.devices.forEachIndexed { index, device ->
                val facingName = cameraString(
                    when (device.facing) {
                        CameraFacing.Front -> CameraStrings.FrontCamera
                        CameraFacing.Back -> CameraStrings.BackCamera
                        CameraFacing.Unknown -> CameraStrings.OtherCamera
                    },
                )
                StapelListItem(
                    headline = device.label.ifBlank { facingName },
                    supporting = if (device.label.isBlank()) null else facingName,
                    leading = {
                        StapelIconView(
                            StapelIcon(
                                when (device.facing) {
                                    CameraFacing.Front -> "user"
                                    CameraFacing.Back -> "camera"
                                    CameraFacing.Unknown -> "device"
                                },
                            ),
                            contentDescription = null,
                        )
                    },
                    onClick = { onPick(device) },
                    selected = device.id == live.selected?.id,
                    testTag = CameraCaptureTags.DEVICE_PREFIX + index,
                    event = CameraEvents.Switched.with("count" to count, "facing" to device.facing.wire),
                )
            }
        }
    }
}

private fun liveOf(state: CaptureState): CaptureState.Live? = when (state) {
    is CaptureState.Live -> state
    is CaptureState.Capturing -> state.live
    is CaptureState.Preview -> state.live
    else -> null
}

private fun streamOf(state: CaptureState): CameraStream? = when (state) {
    is CaptureState.Starting -> state.stream
    is CaptureState.Preview -> state.live.stream.takeIf { it.live }
    else -> liveOf(state)?.stream
}

private val SHUTTER_SIZE = 76.dp
private const val DISABLED_ALPHA = 0.4f
