package stapel.chat.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import stapel.audio.AudioSource
import stapel.audio.RecordedAudio
import stapel.ui.LocalStapelReduceMotion
import stapel.ui.StapelIconIds
import stapel.ui.StapelInput
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.runtime.Untracked
import stapel.ui.stapelString
import stapel.ui.tracked
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

/** The voice part of the composer: the recording state, the draft and its two actions. */
internal class ComposerVoice(
    val state: ChatVoiceState,
    val draft: RecordedAudio?,
    val onSendDraft: () -> Unit,
    val onDiscardDraft: () -> Unit,
    val onOpenSettings: (() -> Unit)?,
)

/** The voice button's room at the end of the row: its disc and the 4 dp before it. */
internal val MicArea = ComposerMetrics.Height + 4.dp

/** The badge above the held voice button that a slide up reaches. */
@Composable
internal fun LockBadge(modifier: Modifier = Modifier) {
    val skin = chatSkin()
    val label = stapelString(ChatUiStrings.VoiceLock)
    skin.Floating(RoundedCornerShape(16.dp), modifier.size(32.dp).semantics { contentDescription = label }.testTag(ChatTestTags.LOCK_BADGE)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            ChatGlyph(StapelIconIds.Lock, StapelTheme.colors.textMuted, size = 18.dp)
        }
    }
}

/**
 * The voice button, in the send button's place while the composer is empty. On touch it is one
 * continuous press: down starts, release sends, a slide toward the start cancels (sticky), a slide up
 * locks; the button follows the finger (clamped) and grows 2× (1.5× near the cancel) through a graphics
 * layer, so the row never changes size. Under a pointer a click starts a locked recording. Locked or
 * holding a draft it is a plain send button. Accessibility: a click action starts a locked recording.
 */
@Composable
internal fun MicButton(voice: ComposerVoice) {
    val state = voice.state
    val skin = chatSkin()
    val palette = skin.palette()
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val still = LocalStapelReduceMotion.current
    val pointer = StapelTheme.layout.input == StapelInput.Pointer
    val cancelPx = with(density) { ChatVoiceState.CANCEL_SLIDE.toPx() }
    val lockPx = with(density) { ChatVoiceState.LOCK_SLIDE.toPx() }
    val phase = state.phase
    val held = phase == VoicePhase.Recording
    val sends = phase == VoicePhase.Locked || voice.draft != null
    val slideX = state.slideX(density)
    val slideY = state.slide.value.y
    val progress = (slideX / cancelPx).coerceIn(0f, 1f)
    val scale by animateFloatAsState(if (held) 2f - 0.5f * progress else 1f, if (still) snap() else tween(180), label = "mic-scale")
    val label = stapelString(if (held || sends) ChatUiStrings.VoiceSend else ChatUiStrings.VoiceRecord)
    val sendTap = tracked(VOICE_STATE_RECORDS) { if (voice.draft != null) voice.onSendDraft() else state.sendLocked() }
    val pressTap = tracked(VOICE_STATE_RECORDS) { state.press(lockOnStart = true) }
    // A click's pressed state is the round button's, not the square slot's (the held gesture draws none).
    val gesture = when {
        sends -> Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = sendTap)
        pointer -> Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = pressTap)
        else -> Modifier
            .semantics {
                role = Role.Button
                onClick { pressTap(); true }
            }
            .pointerInput(state, rtl, cancelPx, lockPx) { holdToRecord(state, rtl, cancelPx, lockPx, still) }
    }
    Box(
        Modifier.size(ComposerMetrics.Height).then(gesture).semantics { contentDescription = label }.testTag(ChatTestTags.MIC),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .offset { IntOffset(-slideX.roundToInt(), slideY.roundToInt()) }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
        ) {
            if (held || sends || phase == VoicePhase.Starting) {
                Box(Modifier.size(ComposerMetrics.Height).clip(CircleShape).background(palette.accent), contentAlignment = Alignment.Center) {
                    ChatGlyph(ChatIconIds.Send, palette.onAccent, size = 20.dp)
                }
            } else {
                skin.Floating(CircleShape, Modifier.size(ComposerMetrics.Height)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ChatGlyph(ChatIconIds.Mic, StapelTheme.colors.textMuted, size = 22.dp) }
                }
            }
        }
    }
}

/** The voice state records started, locked, cancelled and sent itself once the outcome is known. */
private val VOICE_STATE_RECORDS: Untracked = Untracked("the voice state records the outcome: started, locked, cancelled, sent")

/** The press-and-hold gesture: one pointer from down to up, never a hold delay. */
private suspend fun PointerInputScope.holdToRecord(state: ChatVoiceState, rtl: Boolean, cancelPx: Float, lockPx: Float, still: Boolean) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        state.press(lockOnStart = false)
        var locked = false
        var ended = false
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                change.consume()
                if (!change.pressed) break
                val dx = change.position.x - down.position.x
                val dy = change.position.y - down.position.y
                val startward = if (rtl) dx else -dx
                state.slideTo(startward.coerceIn(0f, cancelPx), dy.coerceIn(-lockPx, 0f))
                if (startward >= cancelPx) state.armCancel()
                if (!state.cancelArmed && dy <= -lockPx) {
                    locked = true
                    state.lock()
                    break
                }
            }
            ended = true
        } finally {
            // A gesture cut short (the pointer cancelled, the button left the screen) discards like a cancel.
            if (!ended) state.armCancel()
            if (!locked) state.release()
            state.settle(still)
        }
    }
}

/** The recording pill over the composer: the blinking dot, the timer, then "Slide to cancel" or, locked, "Cancel". */
@Composable
internal fun RecordingPill(state: ChatVoiceState, modifier: Modifier = Modifier) {
    val skin = chatSkin()
    val palette = skin.palette()
    val colors = StapelTheme.colors
    val density = LocalDensity.current
    val still = LocalStapelReduceMotion.current
    val time = recordingClock(state.elapsed)
    val cancelTap = tracked(VOICE_STATE_RECORDS) { state.cancelLocked() }
    val spoken = stapelString(ChatUiStrings.VoiceRecording, "time" to time)
    skin.Floating(RoundedCornerShape(ComposerMetrics.Corner), modifier.semantics { stateDescription = spoken }.testTag(ChatTestTags.RECORDING)) {
        Box(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
            Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                val dot = if (still) {
                    1f
                } else {
                    val blink = rememberInfiniteTransition(label = "rec-dot")
                    blink.animateFloat(1f, 0.15f, infiniteRepeatable(tween(600, easing = LinearEasing), RepeatMode.Reverse), label = "rec-dot-alpha").value
                }
                Box(Modifier.size(8.dp).graphicsLayer { alpha = dot }.clip(CircleShape).background(colors.error))
                Spacer(Modifier.width(10.dp))
                StapelText(time, Modifier.testTag(ChatTestTags.RECORDING_TIMER), style = metaTextStyle(), color = colors.text, maxLines = 1)
            }
            // Centred on the row, not the pill: the pill stops short of the voice button.
            val shift = with(density) { (MicArea / 2).toPx() }
            if (state.phase == VoicePhase.Locked) {
                StapelText(
                    stapelString(ChatUiStrings.VoiceCancel),
                    Modifier.align(Alignment.Center).offset { IntOffset(shift.roundToInt(), 0) }
                        .clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = cancelTap)
                        .padding(horizontal = 16.dp, vertical = 6.dp).testTag(ChatTestTags.RECORDING_CANCEL),
                    style = StapelTheme.type.bodySmall,
                    color = palette.accent,
                    maxLines = 1,
                )
            } else {
                val cancelPx = with(density) { ChatVoiceState.CANCEL_SLIDE.toPx() }
                val slide = state.slideX(density)
                val progress = if (state.cancelArmed) 1f else (slide / cancelPx).coerceIn(0f, 1f)
                Row(
                    Modifier.align(Alignment.Center)
                        .offset { IntOffset((shift - slide / 2f).roundToInt(), 0) }
                        .alpha(1f - progress)
                        .testTag(ChatTestTags.RECORDING_HINT),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChatGlyph(StapelIconIds.ChevronRight, colors.text, Modifier.graphicsLayer { scaleX = -1f }, size = 14.dp)
                    Spacer(Modifier.width(2.dp))
                    StapelText(stapelString(ChatUiStrings.VoiceSlideToCancel), style = StapelTheme.type.caption, color = colors.text, maxLines = 1)
                }
            }
        }
    }
}

/** The voice draft over the composer: delete, then the recording as a playable voice. */
@Composable
internal fun DraftPill(draft: RecordedAudio, onDiscard: () -> Unit, modifier: Modifier = Modifier) {
    val skin = chatSkin()
    val colors = StapelTheme.colors
    skin.Floating(RoundedCornerShape(ComposerMetrics.Corner), modifier.testTag(ChatTestTags.VOICE_DRAFT)) {
        Row(Modifier.fillMaxSize().padding(start = 3.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val label = stapelString(ChatUiStrings.VoiceDiscardDraft)
            Box(
                Modifier.size(ComposerMetrics.Disc).clip(CircleShape)
                    .clickable(role = Role.Button, onClick = tracked(ChatUiEvents.VoiceDraftDiscarded) { onDiscard() })
                    .semantics { contentDescription = label }.testTag(ChatTestTags.VOICE_DRAFT_DISCARD),
                contentAlignment = Alignment.Center,
            ) { ChatGlyph(ChatIconIds.Trash, colors.error, size = 20.dp) }
            Spacer(Modifier.width(4.dp))
            DraftVoice(draft, Modifier.weight(1f))
        }
    }
}

/** The draft as a compact voice line: a smaller disc, the waveform and the length, no meta. */
@Composable
private fun DraftVoice(draft: RecordedAudio, modifier: Modifier) {
    val spec = androidx.compose.runtime.remember(draft) {
        VoiceSpec(DRAFT_VOICE_ID, AudioSource.Stored(draft.handle), draft.duration.inWholeMilliseconds, null, draft.levels)
    }
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        VoiceLine(spec, compact = true)
    }
}

/** The playback id of the composer's voice draft. */
internal const val DRAFT_VOICE_ID: String = "draft"

/**
 * Where [VoiceHintStrip] appears, [gap] above what follows. The region is there before the line is: a screen reader
 * announces what changes inside a live region, not a region that arrives with its text. Empty, it takes no room.
 */
@Composable
internal fun VoiceNotice(voice: ComposerVoice, gap: Dp) {
    val empty = voice.state.hint == null
    Box(
        Modifier
            .layout { measurable, constraints ->
                // One pixel: a region without a size is not there for a screen reader.
                val placeable = measurable.measure(if (empty) Constraints.fixed(1, 1) else constraints)
                layout(if (empty) 0 else placeable.width, if (empty) 0 else placeable.height) { placeable.place(0, 0) }
            }
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(ChatTestTags.VOICE_NOTICE)
            .padding(bottom = if (empty) 0.dp else gap),
    ) { VoiceHintStrip(voice) }
}

/**
 * The line about the voice button above the composer: "Hold to record", the microphone being
 * unavailable, or the permission explanation with "Open settings" when the app can open them. It leaves by itself after
 * the time it takes to read, longer when the person asked the system for more time.
 */
@Composable
internal fun VoiceHintStrip(voice: ComposerVoice) {
    val hint = voice.state.hint ?: return
    val byHand = voice.state.hintWords != null
    val open = voice.onOpenSettings.takeIf { hint == VoiceHint.NeedsSettings && !byHand }
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(voice.state, voice.state.hintTurn) {
        val usual = (if (hint == VoiceHint.TooShort) 4.seconds else 8.seconds).inWholeMilliseconds
        delay(accessibility?.calculateRecommendedTimeoutMillis(usual, containsText = true, containsControls = open != null) ?: usual)
        voice.state.clearHint()
    }
    val skin = chatSkin()
    val colors = StapelTheme.colors
    val openSettings = tracked(ChatUiEvents.VoiceSettingsOpened) {
        voice.state.clearHint()
        voice.onOpenSettings?.invoke()
    }
    val text = stapelString(
        voice.state.hintWords ?: when (hint) {
            VoiceHint.TooShort -> ChatUiStrings.VoiceTooShort
            VoiceHint.NeedsSettings -> ChatUiStrings.VoicePermission
            VoiceHint.Unavailable -> ChatUiStrings.VoiceUnavailable
        },
    )
    skin.Floating(RoundedCornerShape(20.dp), Modifier.fillMaxWidth().testTag(ChatTestTags.VOICE_HINT)) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            StapelText(text, Modifier.weight(1f).padding(vertical = 4.dp), style = StapelTheme.type.bodySmall, color = colors.text)
            if (open != null) {
                StapelText(
                    stapelString(ChatUiStrings.VoiceOpenSettings),
                    Modifier.clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = openSettings).padding(horizontal = 10.dp, vertical = 6.dp).testTag(ChatTestTags.VOICE_SETTINGS),
                    style = StapelTheme.type.label,
                    color = chatSkin().palette().accent,
                    maxLines = 1,
                )
            }
        }
    }
}
