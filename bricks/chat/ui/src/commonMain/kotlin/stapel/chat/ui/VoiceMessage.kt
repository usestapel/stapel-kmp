package stapel.chat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.decodeToImageBitmap
import stapel.audio.AudioFailure
import stapel.audio.AudioSource
import stapel.audio.PlaybackSpeed
import stapel.audio.PlaybackState
import stapel.audio.waveformOf
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.model.OutboxVoice
import stapel.chat.model.isUnavailable
import stapel.image.PreviewKind
import stapel.image.decodePreview
import stapel.ui.StapelIconIds
import stapel.ui.Track
import stapel.ui.StapelProgress
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.rememberTrack
import stapel.ui.stapelString
import stapel.ui.tracked
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/** The voice bubble's geometry (the reference chat's numbers). */
internal object VoiceMetrics {
    val Width = 200.dp
    val Disc = 40.dp
    val WaveHeight = 22.dp
    val Bar = 3.dp
    val Gap = 2.dp
    const val FLOOR: Float = 0.06f
    const val UNPLAYED_ALPHA: Float = 0.35f
}

/** The attachment type of a voice message. */
internal const val VOICE_TYPE: String = OutboxVoice.ATTACHMENT_TYPE

/**
 * What one voice bubble draws.
 *
 * @property id the playback id ([ChatTestTags.voice]).
 * @property source what plays; null = nothing to play (the server gave no link, or the file is gone).
 * @property durationMs the known length (the server's `duration_ms`, else the recorder's), or null.
 * @property preview the server's waveform strip (`preview_b64` of kind `waveform`), drawn first when present.
 * @property levels the recorder's own level trace (a recording made on this device), else null.
 */
internal class VoiceSpec(val id: String, val source: AudioSource?, val durationMs: Long?, val preview: String?, val levels: List<Float>?)

/** The voice spec of a committed attachment; [local] is what this device recorded for it, when it did. */
internal fun voiceSpec(id: String, attachment: AttachmentResponse, local: OutboxVoice?): VoiceSpec = VoiceSpec(
    id = id,
    source = attachment.href?.takeIf { it.isNotBlank() && !attachment.isUnavailable }?.let { AudioSource.Url(it) },
    durationMs = attachment.durationMs?.toLong() ?: local?.durationMs,
    preview = attachment.previewB64?.takeIf { attachment.previewKind == "waveform" && it.isNotBlank() },
    levels = local?.waveform,
)

/** The voice spec of a recording still on this device (a pending send). */
internal fun voiceSpec(id: String, voice: OutboxVoice): VoiceSpec =
    VoiceSpec(id, AudioSource.Stored(voice.handle), voice.durationMs, null, voice.waveform)

/** `m:ss` of [ms]. */
internal fun voiceClock(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

/** `m:ss,cs` of [elapsed]: the recording timer, moving below the second so it reads as running. */
internal fun recordingClock(elapsed: Duration): String {
    val ms = elapsed.inWholeMilliseconds.coerceAtLeast(0)
    val cs = (ms % 1000) / 10
    return "${voiceClock(ms)},${cs.toString().padStart(2, '0')}"
}

private fun PlaybackState.durationOrNull(): Duration? = when (this) {
    is PlaybackState.Playing -> duration
    is PlaybackState.Paused -> duration
    is PlaybackState.Ended -> duration
    else -> null
}?.takeIf { it.isPositive() }

private fun PlaybackState.position(): Duration = when (this) {
    is PlaybackState.Playing -> position
    is PlaybackState.Paused -> position
    else -> Duration.ZERO
}

/**
 * A voice message: the play / pause disc (a spinner while loading, retry after a failure), the waveform
 * (the server's strip when it has one, else the recorder's levels, else a flat line) split into played
 * and unplayed at the position, which a tap or a drag on it moves; under it the length (the position
 * while playing) or why it does not play, the speed step where the platform can change it, and [meta] (time and ticks) at the end.
 */
@Composable
internal fun VoiceMessage(spec: VoiceSpec, mine: Boolean, modifier: Modifier = Modifier, meta: @Composable () -> Unit) {
    val palette = chatSkin().palette()
    VoiceRow(spec, palette.text(mine), palette.meta(mine), VoiceMetrics.Disc, modifier.width(VoiceMetrics.Width), meta)
}

/** A voice line without meta, as wide as it is given, with a smaller disc ([compact]: the composer's draft). */
@Composable
internal fun VoiceLine(spec: VoiceSpec, compact: Boolean, modifier: Modifier = Modifier) {
    val colors = StapelTheme.colors
    VoiceRow(spec, colors.text, colors.textMuted, if (compact) 32.dp else VoiceMetrics.Disc, modifier.fillMaxWidth()) {}
}

@Composable
private fun VoiceRow(spec: VoiceSpec, ink: Color, metaInk: Color, disc: Dp, modifier: Modifier, meta: @Composable () -> Unit) {
    val palette = chatSkin().palette()
    val playback = LocalVoicePlayback.current
    val track = playback?.track(spec.id)
    // A failure is of the address that failed, not of one that came since.
    val state = track?.state?.takeUnless { it is PlaybackState.Failed && it.source != spec.source } ?: PlaybackState.Idle
    val totalMs = spec.durationMs ?: state.durationOrNull()?.inWholeMilliseconds ?: 0L
    val positionMs = state.position().inWholeMilliseconds
    val fraction = track?.scrubFraction ?: track?.pendingFraction ?: if (totalMs > 0) (positionMs.toFloat() / totalMs).coerceIn(0f, 1f) else 0f
    val playing = state is PlaybackState.Playing
    val failure = (state as? PlaybackState.Failed)?.failure
    val gone = spec.source == null || failure is AudioFailure.Http && isGoneStatus(failure.status)
    val label = stapelString(ChatUiStrings.VoiceMessage)
    Row(
        modifier.semantics { contentDescription = label }.testTag(ChatTestTags.voice(spec.id)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayDisc(spec, state, failure, gone, track, disc)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Waveform(spec, fraction, ink, track.takeUnless { gone }, Modifier.fillMaxWidth().height(VoiceMetrics.WaveHeight).testTag(ChatTestTags.voiceWave(spec.id)))
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val meta2 = metaInk
                when {
                    gone -> StapelText(
                        stapelString(ChatUiStrings.AttachmentUnavailable), Modifier.weight(1f).testTag(ChatTestTags.voiceReason(spec.id)),
                        style = metaTextStyle(), color = meta2, maxLines = 2,
                    )
                    failure is AudioFailure.Unsupported -> StapelText(
                        stapelString(ChatUiStrings.VoiceUnsupported), Modifier.weight(1f), style = metaTextStyle(), color = palette.failed, maxLines = 2,
                    )
                    failure != null -> StapelText(stapelString(ChatUiStrings.VoiceFailed), Modifier.weight(1f), style = metaTextStyle(), color = palette.failed, maxLines = 1)
                    else -> {
                        val shown = if (playing || track?.scrubFraction != null) {
                            if (track?.scrubFraction != null) (totalMs * fraction).toLong() else positionMs
                        } else {
                            totalMs
                        }
                        StapelText(voiceClock(shown), Modifier.testTag(ChatTestTags.voiceTime(spec.id)), style = metaTextStyle(), color = meta2, maxLines = 1)
                        if (playback?.speedSupported == true && track != null && state !is PlaybackState.Idle) SpeedChip(spec.id, track.speed, ink) { track.nextSpeed() }
                        Spacer(Modifier.weight(1f))
                    }
                }
                meta()
            }
        }
    }
}

@Composable
private fun PlayDisc(spec: VoiceSpec, state: PlaybackState, failure: AudioFailure?, gone: Boolean, track: VoiceTrack?, disc: Dp) {
    val palette = chatSkin().palette()
    val source = spec.source
    val final = gone || failure is AudioFailure.Unsupported
    val enabled = track != null && source != null && !final
    val label = stapelString(
        when {
            failure != null && !final -> ChatUiStrings.VoiceRetry
            state is PlaybackState.Playing || state is PlaybackState.Loading -> ChatUiStrings.VoicePause
            else -> ChatUiStrings.VoicePlay
        },
    )
    val pausing = state is PlaybackState.Playing || state is PlaybackState.Loading
    val toggle = tracked(
        if (pausing) ChatUiEvents.VoicePaused else ChatUiEvents.VoicePlayed.with("retry" to (failure != null).toString()),
    ) { if (track != null && source != null) track.toggle(source) }
    Box(
        Modifier.size(disc).clip(CircleShape).background(if (enabled) palette.accent else palette.accent.copy(alpha = 0.5f))
            .clickable(role = Role.Button, enabled = enabled, onClick = toggle)
            .semantics { contentDescription = label }
            .testTag(ChatTestTags.voicePlay(spec.id)),
        contentAlignment = Alignment.Center,
    ) {
        when {
            state is PlaybackState.Loading -> StapelProgress(modifier = Modifier.size(20.dp))
            final -> ChatGlyph(ChatIconIds.Alert, palette.onAccent, size = 22.dp)
            failure != null -> ChatGlyph(StapelIconIds.Refresh, palette.onAccent, size = 22.dp)
            state is PlaybackState.Playing -> ChatGlyph(ChatIconIds.Pause, palette.onAccent, size = 22.dp)
            else -> ChatGlyph(ChatIconIds.Play, palette.onAccent, size = 22.dp)
        }
    }
}

@Composable
private fun SpeedChip(id: String, speed: PlaybackSpeed, ink: Color, onClick: () -> Unit) {
    val text = when (speed) {
        PlaybackSpeed.Normal -> "1×"
        PlaybackSpeed.OneAndHalf -> "1.5×"
        PlaybackSpeed.Twice -> "2×"
    }
    val label = stapelString(ChatUiStrings.VoiceSpeed, "speed" to text)
    val next = when (speed.next()) {
        PlaybackSpeed.Normal -> "1"
        PlaybackSpeed.OneAndHalf -> "1.5"
        PlaybackSpeed.Twice -> "2"
    }
    val step = tracked(ChatUiEvents.VoiceSpeedChanged.with("speed" to next)) { onClick() }
    StapelText(
        text,
        Modifier.padding(start = 6.dp).clip(RoundedCornerShape(8.dp)).background(ink.copy(alpha = 0.12f))
            .clickable(role = Role.Button, onClick = step)
            .semantics { contentDescription = label }
            .padding(horizontal = 5.dp, vertical = 1.dp)
            .testTag(ChatTestTags.voiceSpeed(id)),
        style = metaTextStyle(),
        color = ink,
        maxLines = 1,
    )
}

/** The server's waveform strip as a bitmap, or null when it is absent or does not decode. */
@Composable
private fun rememberStrip(preview: String?): ImageBitmap? = remember(preview) {
    val bytes = preview?.let { decodePreview(it, PreviewKind.Waveform) }?.bytes ?: return@remember null
    try {
        bytes.decodeToImageBitmap()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/**
 * The waveform at [fraction] played (from the start of the line: the right in right to left). A tap or
 * a drag on it seeks; the whole gesture is consumed, so neither the reply swipe of the bubble nor the
 * host's swipe back starts on it.
 */
@Composable
private fun Waveform(spec: VoiceSpec, fraction: Float, ink: Color, track: VoiceTrack?, modifier: Modifier) {
    val strip = rememberStrip(spec.preview)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val levels = spec.levels
    val seekable = track != null && spec.source != null
    val record = rememberTrack()
    Canvas(
        modifier
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                if (seekable) setProgress { target -> record(ChatUiEvents.VoiceSought, mapOf("via" to "accessibility")); track.seek(target); true }
            }
            .then(if (seekable) Modifier.pointerInput(track, rtl, record) { seekGesture(track, rtl, record) } else Modifier),
    ) {
        val played = ink
        val rest = ink.copy(alpha = ink.alpha * VoiceMetrics.UNPLAYED_ALPHA)
        val cut = if (rtl) size.width * (1f - fraction) else size.width * fraction
        if (strip != null) {
            val dst = IntSize(size.width.toInt(), size.height.toInt())
            val (left, right) = if (rtl) rest to played else played to rest
            clipRect(right = cut) { drawImage(strip, dstSize = dst, colorFilter = ColorFilter.tint(left)) }
            clipRect(left = cut) { drawImage(strip, dstSize = dst, colorFilter = ColorFilter.tint(right)) }
        } else {
            val gap = VoiceMetrics.Gap.toPx()
            val n = ((size.width + gap) / (VoiceMetrics.Bar.toPx() + gap)).toInt().coerceAtLeast(1)
            val values = levels?.let { waveformOf(it, n) } ?: List(n) { 0f }
            val bar = (size.width - gap * (n - 1)) / n
            val radius = CornerRadius(1.dp.toPx())
            values.forEachIndexed { i, a ->
                val h = size.height * (VoiceMetrics.FLOOR + (1f - VoiceMetrics.FLOOR) * a.coerceIn(0f, 1f))
                val start = i * (bar + gap)
                val x = if (rtl) size.width - start - bar else start
                drawRoundRect(if (i.toFloat() / n < fraction) played else rest, Offset(x, (size.height - h) / 2f), Size(bar, h), radius)
            }
        }
    }
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.seekGesture(track: VoiceTrack, rtl: Boolean, record: Track) {
    fun fractionAt(x: Float): Float {
        val f = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
        return if (rtl) 1f - f else f
    }
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        track.scrub(fractionAt(down.position.x))
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                change.consume()
                if (!change.pressed) break
                track.scrub(fractionAt(change.position.x))
            }
        } finally {
            if (track.commitScrub()) record(ChatUiEvents.VoiceSought, mapOf("via" to "gesture"))
        }
    }
}
