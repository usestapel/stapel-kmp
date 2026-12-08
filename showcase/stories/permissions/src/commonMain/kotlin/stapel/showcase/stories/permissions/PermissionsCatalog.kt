package stapel.showcase.stories.permissions

import androidx.compose.ui.unit.dp
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionScenario
import stapel.permissions.PromptStep
import stapel.permissions.ScenarioPurpose
import stapel.permissions.bluetooth.Bluetooth
import stapel.permissions.calendar.Calendar
import stapel.permissions.camera.Camera
import stapel.permissions.contacts.Contacts
import stapel.permissions.location.LocationAlways
import stapel.permissions.location.LocationWhenInUse
import stapel.permissions.microphone.Microphone
import stapel.permissions.motion.Motion
import stapel.permissions.notifications.Notifications
import stapel.permissions.photos.PhotosRead
import stapel.permissions.tracking.Tracking
import stapel.permissions.ui.PermissionPromptDialog
import stapel.permissions.ui.PermissionsUiBundle
import stapel.showcase.CanvasOptions
import stapel.showcase.Knob
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryState

/** The kinds a reviewer can switch between in the playground. */
private enum class PromptKind(val kind: PermissionKind) {
    Notifications(PermissionKind.Notifications),
    Microphone(PermissionKind.Microphone),
    Camera(PermissionKind.Camera),
    Photos(PermissionKind.PhotosRead),
    Location(PermissionKind.LocationWhenInUse),
    LocationAlways(PermissionKind.LocationAlways),
    Contacts(PermissionKind.Contacts),
    Calendar(PermissionKind.Calendar),
    Bluetooth(PermissionKind.Bluetooth),
    Motion(PermissionKind.Motion),
    Tracking(PermissionKind.Tracking),
    Custom(PermissionKind("acme.nfc")),
}

private val kindKnob = Knob.enumOf("kind", "Kind", PromptKind.Notifications)

private fun state(id: String, title: String, kind: PromptKind, locale: String? = null, rtl: Boolean = false, wide: Boolean = false) =
    StoryState(id, title, values = mapOf(kindKnob.key to kind), rtl = rtl, locale = locale, width = if (wide) 1024.dp else null)

private val canvas = CanvasOptions(padding = 0.dp, height = 640.dp)

private fun prompt(step: PromptStep, purpose: ScenarioPurpose, title: String, description: String, states: List<StoryState>, snippet: String? = null) = Story(
    step.wire, title, "Permissions", StoryKind.Composite,
    description = description,
    states = states,
    knobs = listOf(kindKnob),
    canvas = canvas,
    snippet = snippet,
) {
    val kind = value(kindKnob).kind
    val scenario = PermissionScenario("story.${kind.id}", kind, purpose)
    PermissionPromptDialog(scenario, step, onChoice = { event(it.name.lowercase()) })
}

private val ask = prompt(
    PromptStep.Ask, ScenarioPurpose.Essential, "Ask",
    "Our own prompt before the system dialog: the kind's icon, why the app asks, continue (then the system asks) or not now. " +
        "A sheet on a phone, a modal in a wide window.",
    listOf(
        state("default", "Notifications", PromptKind.Notifications),
        state("microphone", "Microphone", PromptKind.Microphone),
        state("camera", "Camera", PromptKind.Camera),
        state("location", "Location", PromptKind.Location),
        state("ru", "Russian", PromptKind.Microphone, locale = "ru"),
        state("rtl", "Right to left", PromptKind.Camera, locale = "ar", rtl = true),
        state("wide", "Wide window (modal)", PromptKind.Notifications, wide = true),
    ),
    snippet = "val voice = PermissionScenario(\"chat.voice\", PermissionKind.Microphone, ScenarioPurpose.Essential)\n" +
        "if (permissions.request(voice).granted) recorder.start()",
)

private val deniedSoft = prompt(
    PromptStep.DeniedSoft, ScenarioPurpose.Essential, "Refused, first time",
    "After a refusal the system no longer asks: the prompt says where to turn it on and opens the settings, or not now.",
    listOf(
        state("default", "Microphone", PromptKind.Microphone),
        state("photos", "Photos", PromptKind.Photos),
        state("ru", "Russian", PromptKind.Notifications, locale = "ru"),
        state("wide", "Wide window (modal)", PromptKind.Microphone, wide = true),
    ),
)

private val deniedDestructive = prompt(
    PromptStep.DeniedDestructive, ScenarioPurpose.Opportunistic, "Refused, later",
    "Later refusals of an opportunistic scenario: open the settings, or don't show this scenario's prompt again.",
    listOf(
        state("default", "Notifications", PromptKind.Notifications),
        state("contacts", "Contacts", PromptKind.Contacts),
        state("ru", "Russian", PromptKind.Notifications, locale = "ru"),
        state("wide", "Wide window (modal)", PromptKind.Notifications, wide = true),
    ),
)

/** The permission prompts' stories. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "permissions",
    title = "Permissions",
    stories = listOf(ask, deniedSoft, deniedDestructive),
    environment = StoryEnvironment(bundles = listOf(PermissionsUiBundle), locales = listOf("en", "ru")),
)
