package stapel.showcase.stories.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import stapel.runtime.Tracking
import stapel.runtime.Untracked
import stapel.showcase.CanvasOptions
import stapel.showcase.Knob
import stapel.showcase.Story
import stapel.showcase.StoryKind
import stapel.showcase.StoryState
import stapel.ui.StapelIconButton
import stapel.ui.StapelIconIds
import stapel.ui.StapelImageSourceMenu

private val chooserOpen = Knob.Flag("open", "Open", true)
private val cameraKnob = Knob.Flag("camera", "Camera available", true)
private val galleryKnob = Knob.Flag("gallery", "Gallery available", true)

/** The camera / gallery chooser at an attach button: both actions, or only the one the platform offers. */
internal val imageSourceStory = Story(
    "image-source-chooser", "Image source chooser", "Composites", StoryKind.Composite,
    description = "StapelImageSourceChooser / StapelImageSourceMenu: «Take a photo» and «Choose from gallery» in the skin's menu at the " +
        "caller's control. An action is listed only when its source is available (LocalStapelCamera.isCameraAvailable, " +
        "LocalStapelImagePicker.available); with one source the control launches it directly, with none the control is hidden.",
    knobs = listOf(chooserOpen, cameraKnob, galleryKnob),
    states = listOf(
        StoryState("default", "Both sources"),
        StoryState("gallery-only", "Gallery only (a desktop browser)", mapOf("camera" to false)),
        StoryState("rtl", "Both sources, right to left", rtl = true, locale = "ar"),
    ),
    canvas = CanvasOptions(height = 220.dp),
    snippet = "StapelImageSourceChooser(onPicked = { pictures -> queue.addAll(pictures) }, facing = CameraFacing.Front) { open ->\n" +
        "    if (open != null) StapelIconButton(StapelIconIds.Paperclip, attachLabel, open, event = ChatEvents.AttachOpened)\n" +
        "}",
) {
    var open by remember(value(chooserOpen)) { mutableStateOf(value(chooserOpen)) }
    Box(Modifier.fillMaxWidth()) {
        StapelImageSourceMenu(
            expanded = open,
            onDismiss = { open = false; event("dismiss") },
            onCamera = if (value(cameraKnob)) ({ event("camera") }) else null,
            onGallery = if (value(galleryKnob)) ({ event("gallery") }) else null,
            modifier = Modifier.align(Alignment.TopStart),
        ) {
            StapelIconButton(StapelIconIds.Paperclip, "Attach", { open = true; event("open") }, event = StoryEvent)
        }
    }
}

private val StoryEvent: Tracking = Untracked("story")
