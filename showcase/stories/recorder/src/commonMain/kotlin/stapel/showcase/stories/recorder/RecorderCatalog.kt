package stapel.showcase.stories.recorder

import androidx.compose.ui.unit.dp
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.microphone.Microphone
import stapel.recorder.FinalizeReason
import stapel.recorder.FinishedRecording
import stapel.recorder.PausedBy
import stapel.recorder.RecorderFailure
import stapel.recorder.RecorderState
import stapel.recorder.RecordingInterruption
import stapel.recorder.SourceAvailability
import stapel.recorder.SourceKind
import stapel.recorder.ui.RecorderScreen
import stapel.recorder.ui.RecorderUiBundle
import stapel.runtime.EventCatalog
import stapel.showcase.CanvasOptions
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryState
import stapel.ui.skin.ButtonSpec
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private object StoryEvents : EventCatalog("story") {
    val Upload = event("story.upload.pressed", "The story's upload action was pressed")
}

private val states = listOf(
    StoryState("default", "Phone", width = 390.dp),
    StoryState("wide", "Wide window", width = 1200.dp),
)

private val canvas = CanvasOptions(padding = 0.dp, height = 640.dp)

private fun story(
    id: String,
    title: String,
    state: RecorderState = RecorderState.Idle,
    availability: SourceAvailability = SourceAvailability.Available,
    upload: Boolean = false,
) = Story(id, title, "Recorder", StoryKind.Screen, states = states, canvas = canvas) {
    RecorderScreen(
        availability,
        state,
        offerSettings = true,
        fallback = if (upload) ButtonSpec("Upload a file", { event("upload") }, event = StoryEvents.Upload) else null,
    ) { event(it.name.lowercase()) }
}

private val microphone = PermissionKind.Microphone

private val ready = FinishedRecording(
    "story", "story", emptyList(), 754.seconds, Instant.fromEpochMilliseconds(0), null, listOf(SourceKind.Microphone),
)

/** The recording screen's stories. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "recorder",
    title = "Recorder",
    stories = listOf(
        story("unavailable", "Not available yet", availability = SourceAvailability.NotBuiltYet, upload = true),
        story("idle", "Ready to record"),
        story("preparing", "Getting ready", RecorderState.Preparing),
        story("recording", "Recording", RecorderState.Recording(65.seconds, mapOf(SourceKind.Microphone to 0.6f))),
        story("paused", "Paused", RecorderState.Paused(PausedBy.Person, 65.seconds)),
        story("interrupted", "Interrupted", RecorderState.Interrupted(RecordingInterruption.Call, 65.seconds)),
        story("saving", "Saving", RecorderState.Finalizing(FinalizeReason.DiskFull, 65.seconds)),
        story("ready", "Saved", RecorderState.Ready(ready)),
        story("failed", "Failed", RecorderState.Failed(RecorderFailure.Busy), upload = true),
        story("failed-kept", "Failed, the sound is kept", RecorderState.Failed(RecorderFailure.StorageFull, 3_725.seconds)),
        story(
            "failed-permission", "Failed, the permission is off",
            RecorderState.Failed(RecorderFailure.Permission(microphone, PermissionStatus.Denied), 65.seconds),
        ),
        story("over-an-hour", "Over an hour", RecorderState.Recording(3_725.seconds, mapOf(SourceKind.Microphone to 0.3f))),
        story("permission", "Permission needed", availability = SourceAvailability.NeedsPermission(microphone)),
        story("refused", "Permission refused", availability = SourceAvailability.PermissionRefused(microphone), upload = true),
    ),
    environment = StoryEnvironment(bundles = listOf(RecorderUiBundle), locales = listOf("en", "ru", "es")),
)
