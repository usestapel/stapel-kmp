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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionScenario
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.ScenarioPurpose
import stapel.permissions.granted
import stapel.recorder.FinalizeReason
import stapel.recorder.Recorder
import stapel.recorder.RecorderAccount
import stapel.recorder.RecorderFailure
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
import stapel.wire.sameAccount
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

    /** Open the system settings. */
    public const val SETTINGS: String = "stapel.recorder.settings"

    /** Look again. */
    public const val CHECK: String = "stapel.recorder.check"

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

    /** Open the system settings, where a refused permission can be given. */
    Settings,

    /** Look again whether recording is possible. */
    Check,
}

/**
 * The screen for [recorder]: it asks what works, starts a session and follows it. The session is the recorder's, not
 * the screen's: a screen made again (a rotation, a way back) finds it in [Recorder.active] and can stop it.
 *
 * @param account who is signed in, as the ledger is told: a session of anybody else is not shown.
 * @param permissions asks for a missing permission before a start and opens the system settings after a refusal;
 *   without it the screen can only say what is missing.
 * @param fallback the app's way around a missing recorder ("Upload a file").
 */
@Composable
public fun StapelRecorderScreen(
    recorder: Recorder,
    account: RecorderAccount,
    modifier: Modifier = Modifier,
    spec: RecorderSpec = RecorderSpec(),
    permissions: Permissions? = null,
    fallback: ButtonSpec? = null,
) {
    var availability by remember(recorder, spec) { mutableStateOf<SourceAvailability?>(null) }
    var refused by remember(recorder, account) { mutableStateOf<RecorderFailure?>(null) }
    var starting by remember(recorder) { mutableStateOf(false) }
    var asked by remember(recorder, spec) { mutableStateOf(0) }
    var settingsOpened by remember(recorder, spec) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(recorder, spec, asked) { availability = recorder.availability(spec) }
    val active by recorder.active.collectAsState()
    val session = active?.takeIf { account is RecorderAccount.SignedIn && sameAccount(it.ownerAccountId, account.id) }
    val live = session?.state?.collectAsState()?.value
    val state = when {
        live != null && live != RecorderState.Idle -> live
        starting -> RecorderState.Preparing
        else -> refused?.let { RecorderState.Failed(it) } ?: RecorderState.Idle
    }
    RecorderScreen(availability, state, modifier, fallback, offerSettings = permissions != null && !settingsOpened) { intent ->
        when (intent) {
            RecorderIntent.Record -> if (!starting) {
                starting = true
                scope.launch {
                    try {
                        if (mayStart(availability, permissions)) scope.toTheEnd {
                            refused = (recorder.start(spec) as? RecorderStart.Refused)?.failure
                        }.join() else asked++
                    } finally {
                        starting = false
                    }
                }
            }
            RecorderIntent.Pause -> scope.toTheEnd { session?.pause() }
            RecorderIntent.Resume -> scope.toTheEnd { session?.resume() }
            RecorderIntent.Stop -> scope.toTheEnd { session?.stop() }
            RecorderIntent.Done -> {
                refused = null
                asked++
                scope.toTheEnd { session?.close() }
            }
            RecorderIntent.Settings -> {
                val permission = (availability as? SourceAvailability.PermissionRefused)?.permission
                    ?: ((state as? RecorderState.Failed)?.failure as? RecorderFailure.Permission)?.permission
                if (permission != null) scope.launch {
                    permissions?.system?.openSettings(permission)
                    settingsOpened = true
                }
            }
            RecorderIntent.Check -> {
                settingsOpened = false
                refused = null
                asked++
            }
        }
    }
}

/** A command that was given is carried out, also when the screen is gone by then. */
private fun CoroutineScope.toTheEnd(command: suspend () -> Unit): Job =
    launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) { command() } }

private suspend fun mayStart(availability: SourceAvailability?, permissions: Permissions?): Boolean {
    val missing = (availability as? SourceAvailability.NeedsPermission)?.permission ?: return true
    return permissions == null || permissions.request(PermissionScenario("stapel.recorder.record", missing, ScenarioPurpose.Essential)).granted
}

/** The answer that stands in the way of [spec], if any does. */
private suspend fun Recorder.availability(spec: RecorderSpec): SourceAvailability {
    val capabilities = capabilities()
    val answers = spec.sources.map { capabilities.availability(it.kind) }
    return answers.firstOrNull { it is SourceAvailability.Impossible }
        ?: answers.firstOrNull { it == SourceAvailability.NotBuiltYet }
        ?: answers.firstOrNull { it is SourceAvailability.PermissionRefused }
        ?: answers.firstOrNull { it is SourceAvailability.NeedsPermission }
        ?: SourceAvailability.Available
}

/**
 * The stateless screen.
 *
 * @param availability whether the sources can be recorded; null while asking.
 * @param state the session's state ([RecorderState.Idle] without one).
 *   A session that runs or has just ended is drawn whatever [availability] says.
 * @param fallback the app's way around a missing recorder ("Upload a file").
 * @param offerSettings whether [RecorderIntent.Settings] can be answered; else a refusal offers to look again.
 */
@Composable
public fun RecorderScreen(
    availability: SourceAvailability?,
    state: RecorderState,
    modifier: Modifier = Modifier,
    fallback: ButtonSpec? = null,
    offerSettings: Boolean = false,
    onIntent: (RecorderIntent) -> Unit,
) {
    val text = recorderTexts()
    val microphone = StapelIcon("microphone")
    fun around(variant: ButtonVariant) = fallback?.let {
        ButtonSpec(it.label, it.onClick, variant, it.size, it.enabled, it.loading, it.gatedReason, it.leadingIcon, true, it.testTag ?: RecorderTags.FALLBACK, it.event)
    }
    fun button(part: String, intent: RecorderIntent, tag: String, variant: ButtonVariant = ButtonVariant.Primary, wait: String? = null) =
        ButtonSpec(
            text(part), { onIntent(intent) }, variant = variant, enabled = wait == null, gatedReason = wait, fillWidth = true, testTag = tag,
            event = RecorderUiEvents.Pressed.with("button" to intent.name.lowercase()),
        )

    StapelPage(modifier.testTag(RecorderTags.SCREEN)) {
        val missing = availability == SourceAvailability.NotBuiltYet || availability is SourceAvailability.Impossible
        val settings = if (offerSettings) button("settings", RecorderIntent.Settings, RecorderTags.SETTINGS) else button("check", RecorderIntent.Check, RecorderTags.CHECK)
        when {
            state == RecorderState.Idle && availability == null -> Waiting(text("preparing"))
            state == RecorderState.Idle && missing -> EmptyState(
                title = text(if (availability == SourceAvailability.NotBuiltYet) "unavailable.title" else "impossible.title"),
                description = if (availability == SourceAvailability.NotBuiltYet) text("unavailable.body") else null,
                icon = microphone,
                action = around(fallback?.variant ?: ButtonVariant.Primary),
                size = StatusSize.Full,
                testTag = RecorderTags.UNAVAILABLE,
            )
            state == RecorderState.Idle && availability is SourceAvailability.PermissionRefused -> EmptyState(
                title = text(availability.permission.named("refused.title")),
                description = text(if (availability.settingsHelp) "refused.body" else "refused.policy"),
                icon = microphone,
                action = if (availability.settingsHelp) settings else null,
                secondaryAction = around(ButtonVariant.Secondary),
                size = StatusSize.Full,
                testTag = RecorderTags.UNAVAILABLE,
            )
            else -> when (state) {
                RecorderState.Idle -> EmptyState(
                    title = text("idle.title"),
                    description = (availability as? SourceAvailability.NeedsPermission)?.let { text(it.permission.named("idle.permission")) },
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
                    text(interruption(state.cause)), state.elapsed, emptyList(),
                    button("resume", RecorderIntent.Resume, RecorderTags.RESUME, ButtonVariant.Secondary, if (state.canResume) null else text("resume.wait")),
                    button("stop", RecorderIntent.Stop, RecorderTags.STOP),
                )
                is RecorderState.Finalizing ->
                    Waiting(text(if (state.reason == FinalizeReason.DiskFull) "disk_full" else "saving"))
                is RecorderState.Ready -> EmptyState(
                    title = text("ready.title"),
                    modifier = Modifier.announced(),
                    description = clock(state.recording.duration),
                    icon = microphone,
                    action = button("done", RecorderIntent.Done, RecorderTags.DONE),
                    size = StatusSize.Full,
                )
                is RecorderState.Failed -> {
                    val back = button("back", RecorderIntent.Done, RecorderTags.DONE)
                    val off = (state.failure as? RecorderFailure.Permission)?.status == PermissionStatus.Denied
                    EmptyState(
                        title = text("failed.title"),
                        modifier = Modifier.announced(),
                        description = sentences(
                            text(reason(state.failure)),
                            if (state.kept > Duration.ZERO) "${text("kept")} ${clock(state.kept)}" else null,
                        ),
                        icon = microphone,
                        action = if (off && offerSettings) settings else back,
                        secondaryAction = if (off && offerSettings) button("back", RecorderIntent.Done, RecorderTags.DONE, ButtonVariant.Secondary) else around(ButtonVariant.Secondary),
                        size = StatusSize.Full,
                    )
                }
            }
        }
    }
}

/** Read aloud when it appears, as one text: what a person who does not look at the screen waits for. */
private fun Modifier.announced(): Modifier = semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }

/** [parts] one after another, each but the last with a stop at its end. */
private fun sentences(vararg parts: String?): String {
    val given = parts.filterNotNull()
    return given.withIndex().joinToString(" ") { (at, part) -> if (at == given.lastIndex || part.last() in ".!?…") part else "$part." }
}

/** A step that takes a moment: the spinner and what is going on, in words. */
@Composable
private fun Waiting(status: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = StapelTheme.spacing.s7),
        verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s4),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StapelProgress()
        StapelText(status, Modifier.testTag(RecorderTags.STATUS).semantics { liveRegion = LiveRegionMode.Polite }, color = StapelTheme.colors.textMuted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Running(status: String, elapsed: Duration, levels: List<Float>, secondary: ButtonSpec, primary: ButtonSpec) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = StapelTheme.spacing.s7),
        verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s4),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StapelText(status, Modifier.testTag(RecorderTags.STATUS).semantics { liveRegion = LiveRegionMode.Polite }, color = StapelTheme.colors.textMuted, textAlign = TextAlign.Center)
        StapelText(clock(elapsed), Modifier.testTag(RecorderTags.ELAPSED), style = StapelTheme.type.display)
        // Pictures of the sound: read aloud they would talk over the person who is recording.
        for (level in levels) {
            StapelProgress(ProgressKind.Linear, Modifier.fillMaxWidth().clearAndSetSemantics { }, fraction = level.coerceIn(0f, 1f))
        }
        for (spec in listOf(primary, secondary)) {
            StapelButton(
                spec.label, spec.onClick, Modifier.fillMaxWidth(), spec.variant,
                enabled = spec.enabled, gatedReason = spec.gatedReason, fillWidth = true, testTag = spec.testTag, event = spec.event,
            )
        }
    }
}

private fun reason(failure: RecorderFailure): String = when (failure) {
    RecorderFailure.Busy -> "failed.busy"
    RecorderFailure.NoAccount -> "failed.account"
    // One that can still be asked for is not off: the next press asks.
    is RecorderFailure.Permission -> failure.permission.named(if (failure.status == PermissionStatus.CanAsk) "idle.permission" else "refused.title")
    RecorderFailure.StorageFull -> "failed.full"
    RecorderFailure.StorageUnavailable -> "failed.storage"
    RecorderFailure.Discarded -> "failed.discarded"
    RecorderFailure.NotBuiltYet -> "unavailable.title"
    else -> "failed.other"
}

private fun interruption(cause: RecordingInterruption): String = when (cause) {
    RecordingInterruption.Call -> "interrupted.call"
    is RecordingInterruption.SourceRemoved -> "interrupted.source"
    else -> "interrupted"
}

/** The microphone by name; anything else in general words. */
private fun PermissionKind.named(key: String): String = if (id == "microphone") key else "$key.other"

/** `1:05`, `1:01:05`. */
internal fun clock(duration: Duration): String = duration.toComponents { hours, minutes, seconds, _ ->
    val tail = seconds.toString().padStart(2, '0')
    if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$tail" else "$minutes:$tail"
}
