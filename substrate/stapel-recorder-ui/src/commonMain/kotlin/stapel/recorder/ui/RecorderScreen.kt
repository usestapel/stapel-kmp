package stapel.recorder.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import stapel.recorder.FinalizeReason
import stapel.recorder.Recorder
import stapel.recorder.RecorderFailure
import stapel.recorder.RecorderSession
import stapel.recorder.RecorderSpec
import stapel.recorder.RecorderStart
import stapel.recorder.RecorderState
import stapel.recorder.RecordingInterruption
import stapel.recorder.SourceAvailability
import stapel.ui.EmptyState
import stapel.ui.StapelButton
import stapel.ui.StapelIcon
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.StatusSize
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ProgressKind
import kotlin.time.Duration

/** Test tags of [RecorderScreen]. */
public object RecorderTags {
    /** The screen. */
    public const val SCREEN: String = "stapel.recorder"

    /** "Not available yet" and "not possible". */
    public const val UNAVAILABLE: String = "stapel.recorder.unavailable"

    /** The app's own action. */
    public const val FALLBACK: String = "stapel.recorder.fallback"

    /** Start. */
    public const val RECORD: String = "stapel.recorder.record"

    /** Pause. */
    public const val PAUSE: String = "stapel.recorder.pause"

    /** Go on. */
    public const val RESUME: String = "stapel.recorder.resume"

    /** Stop and save. */
    public const val STOP: String = "stapel.recorder.stop"

    /** Leave a finished or failed recording. */
    public const val DONE: String = "stapel.recorder.done"

    /** The status line of a session, also while it prepares or saves. */
    public const val STATUS: String = "stapel.recorder.status"

    /** The recorded time. */
    public const val ELAPSED: String = "stapel.recorder.elapsed"
}

/** What the person did on [RecorderScreen]. */
public enum class RecorderIntent {
    /** Start recording. */
    Record,

    /** Pause. */
    Pause,

    /** Go on. */
    Resume,

    /** Stop and keep. */
    Stop,

    /** Leave a finished or failed recording. */
    Done,
}

/** The screen for [recorder]: it asks what works, starts a session and follows it. */
@Composable
public fun StapelRecorderScreen(
    recorder: Recorder,
    modifier: Modifier = Modifier,
    spec: RecorderSpec = RecorderSpec(),
    fallback: ButtonSpec? = null,
) {
    var availability by remember(recorder, spec) { mutableStateOf<SourceAvailability?>(null) }
    var session by remember(recorder) { mutableStateOf<RecorderSession?>(null) }
    var refused by remember(recorder) { mutableStateOf<RecorderFailure?>(null) }
    var starting by remember(recorder) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(recorder, spec) {
        val capabilities = recorder.capabilities()
        val answers = spec.sources.map { capabilities.availability(it.kind) }
        availability = answers.firstOrNull { it is SourceAvailability.Impossible }
            ?: answers.firstOrNull { it == SourceAvailability.NotBuiltYet }
            ?: answers.firstOrNull { it == SourceAvailability.NeedsPermission }
            ?: SourceAvailability.Available
    }
    val live = session?.state?.collectAsState()?.value
    val state = live ?: refused?.let { RecorderState.Failed(it) } ?: if (starting) RecorderState.Preparing else RecorderState.Idle
    RecorderScreen(availability, state, modifier, fallback) { intent ->
        when (intent) {
            RecorderIntent.Record -> if (!starting) {
                starting = true
                scope.launch {
                    when (val started = recorder.start(spec)) {
                        is RecorderStart.Started -> session = started.session
                        is RecorderStart.Refused -> refused = started.failure
                    }
                    starting = false
                }
            }
            RecorderIntent.Pause -> scope.launch { session?.pause() }
            RecorderIntent.Resume -> scope.launch { session?.resume() }
            RecorderIntent.Stop -> scope.launch { session?.stop() }
            RecorderIntent.Done -> {
                session = null
                refused = null
            }
        }
    }
}

/**
 * The stateless screen.
 *
 * @param availability whether the sources can be recorded; null while asking.
 * @param state the session's state ([RecorderState.Idle] without one).
 * @param fallback the app's way around a missing recorder ("Upload a file").
 */
@Composable
public fun RecorderScreen(
    availability: SourceAvailability?,
    state: RecorderState,
    modifier: Modifier = Modifier,
    fallback: ButtonSpec? = null,
    onIntent: (RecorderIntent) -> Unit,
) {
    val text = recorderTexts()
    val microphone = StapelIcon("microphone")
    val around = fallback?.let {
        ButtonSpec(it.label, it.onClick, it.variant, it.size, it.enabled, it.loading, it.gatedReason, it.leadingIcon, true, it.testTag ?: RecorderTags.FALLBACK, it.event)
    }
    fun button(part: String, intent: RecorderIntent, tag: String, variant: ButtonVariant = ButtonVariant.Primary, enabled: Boolean = true) =
        ButtonSpec(
            text(part), { onIntent(intent) }, variant = variant, enabled = enabled, fillWidth = true, testTag = tag,
            event = RecorderUiEvents.Pressed.with("button" to intent.name.lowercase()),
        )

    StapelPage(modifier.testTag(RecorderTags.SCREEN)) {
        val missing = availability == SourceAvailability.NotBuiltYet || availability is SourceAvailability.Impossible
        when {
            availability == null -> Waiting(text("preparing"))
            missing -> EmptyState(
                title = text(if (availability == SourceAvailability.NotBuiltYet) "unavailable.title" else "impossible.title"),
                description = if (availability == SourceAvailability.NotBuiltYet) text("unavailable.body") else null,
                icon = microphone,
                action = around,
                size = StatusSize.Full,
                testTag = RecorderTags.UNAVAILABLE,
            )
            else -> when (state) {
                RecorderState.Idle -> EmptyState(
                    title = text("idle.title"),
                    description = if (availability == SourceAvailability.NeedsPermission) text("idle.permission") else null,
                    icon = microphone,
                    action = button("record", RecorderIntent.Record, RecorderTags.RECORD),
                    size = StatusSize.Full,
                )
                RecorderState.Preparing -> Waiting(text("preparing"))
                is RecorderState.Recording -> Running(
                    text("recording"), state.elapsed, state.levels.values.toList(),
                    button("pause", RecorderIntent.Pause, RecorderTags.PAUSE, ButtonVariant.Secondary),
                    button("stop", RecorderIntent.Stop, RecorderTags.STOP),
                )
                is RecorderState.Paused -> Running(
                    text("paused"), state.elapsed, emptyList(),
                    button("resume", RecorderIntent.Resume, RecorderTags.RESUME, ButtonVariant.Secondary),
                    button("stop", RecorderIntent.Stop, RecorderTags.STOP),
                )
                is RecorderState.Interrupted -> Running(
                    text(if (state.cause == RecordingInterruption.Call) "interrupted.call" else "interrupted"), state.elapsed, emptyList(),
                    button("resume", RecorderIntent.Resume, RecorderTags.RESUME, ButtonVariant.Secondary, state.canResume),
                    button("stop", RecorderIntent.Stop, RecorderTags.STOP),
                )
                is RecorderState.Finalizing ->
                    Waiting(text(if (state.reason == FinalizeReason.DiskFull) "disk_full" else "saving"))
                is RecorderState.Ready -> EmptyState(
                    title = text("ready.title"),
                    description = clock(state.recording.duration),
                    icon = microphone,
                    action = button("done", RecorderIntent.Done, RecorderTags.DONE),
                    size = StatusSize.Full,
                )
                is RecorderState.Failed -> EmptyState(
                    title = text("failed.title"),
                    description = text(reason(state.failure)),
                    icon = microphone,
                    action = button("back", RecorderIntent.Done, RecorderTags.DONE),
                    secondaryAction = around,
                    size = StatusSize.Full,
                )
            }
        }
    }
}

/** A step that takes a moment: the spinner and what is going on, in words. */
@Composable
private fun Waiting(status: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StapelProgress()
        StapelText(status, Modifier.testTag(RecorderTags.STATUS), color = StapelTheme.colors.textMuted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Running(status: String, elapsed: Duration, levels: List<Float>, secondary: ButtonSpec, primary: ButtonSpec) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StapelText(status, Modifier.testTag(RecorderTags.STATUS), color = StapelTheme.colors.textMuted, textAlign = TextAlign.Center)
        StapelText(clock(elapsed), Modifier.testTag(RecorderTags.ELAPSED), style = StapelTheme.type.display)
        for (level in levels) {
            StapelProgress(ProgressKind.Linear, Modifier.fillMaxWidth(), fraction = level.coerceIn(0f, 1f))
        }
        for (spec in listOf(primary, secondary)) {
            StapelButton(
                spec.label, spec.onClick, Modifier.fillMaxWidth(), spec.variant,
                enabled = spec.enabled, fillWidth = true, testTag = spec.testTag, event = spec.event,
            )
        }
    }
}

private fun reason(failure: RecorderFailure): String = when (failure) {
    RecorderFailure.Busy -> "failed.busy"
    RecorderFailure.NoAccount -> "failed.account"
    is RecorderFailure.Permission -> "failed.permission"
    RecorderFailure.NotBuiltYet -> "unavailable.title"
    is RecorderFailure.Audio -> "failed.other"
}

/** `1:05`, `1:01:05`. */
internal fun clock(duration: Duration): String = duration.toComponents { hours, minutes, seconds, _ ->
    val tail = seconds.toString().padStart(2, '0')
    if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$tail" else "$minutes:$tail"
}
