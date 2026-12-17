package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import stapel.i18n.CoreUiStrings
import stapel.image.DownscalePolicy
import stapel.ui.skin.MenuItemSpec

/** Test tags of the image source chooser (the item tags are the chosen event's id with the source as its key). */
public object ImageSourceTags {
    /** The menu pane. */
    public const val MENU: String = "ui.image_source.menu"

    /** The camera action. */
    public const val CAMERA: String = "ui.image_source.chosen#camera"

    /** The gallery action. */
    public const val GALLERY: String = "ui.image_source.chosen#gallery"
}

/**
 * The «Take a photo» / «Choose from gallery» menu at [anchor], through the skin's `Menu` slot (so a skin's menu
 * is the chooser's look). An action is listed only when its handler is non-null; each records
 * [StapelUiEvents.ImageSourceChosen] with its `source` and then runs — synchronously inside the tap, so a browser
 * camera or file dialog opens within the person's gesture. The caller owns [expanded]; [StapelImageSourceChooser]
 * is the stateful form over [LocalStapelImagePicker] and [LocalStapelCamera].
 *
 * @param label the accessible title of the menu pane.
 */
@Composable
public fun StapelImageSourceMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onCamera: (() -> Unit)?,
    onGallery: (() -> Unit)?,
    modifier: Modifier = Modifier,
    label: String = stapelString(CoreUiStrings.AddPhoto),
    anchor: @Composable () -> Unit,
) {
    val takePhoto = stapelString(CoreUiStrings.TakePhoto)
    val fromGallery = stapelString(CoreUiStrings.ChooseFromGallery)
    val items = buildList {
        if (onCamera != null) {
            add(
                MenuItemSpec(
                    label = takePhoto,
                    onClick = onCamera,
                    icon = StapelIconIds.Camera,
                    testTag = ImageSourceTags.CAMERA,
                    event = StapelUiEvents.ImageSourceChosen.with("source" to "camera"),
                ),
            )
        }
        if (onGallery != null) {
            add(
                MenuItemSpec(
                    label = fromGallery,
                    onClick = onGallery,
                    icon = StapelIconIds.Image,
                    testTag = ImageSourceTags.GALLERY,
                    event = StapelUiEvents.ImageSourceChosen.with("source" to "gallery"),
                ),
            )
        }
    }
    StapelMenu(expanded && items.isNotEmpty(), onDismiss, items, label, modifier, ImageSourceTags.MENU, anchor)
}

/**
 * A photo from the camera or the gallery, for places that offer both (a chat attach, an avatar, a form's photo
 * tiles). [anchor] draws the caller's control and receives `open`: null when neither [camera] nor [picker] offers
 * anything (hide the control); with both, `open` shows the [StapelImageSourceMenu]; with one, `open` launches it
 * directly. [onPicked] gets the pictures (at most [max] from the gallery, one from the camera; empty on cancel),
 * the same [PickedImage]s either way, so the upload code does not care where they came from. The camera photo is
 * normalised under [policy] facing [facing] (an avatar asks for [CameraFacing.Front]).
 *
 * @param label the accessible title of the menu pane.
 */
@Composable
public fun StapelImageSourceChooser(
    onPicked: (List<PickedImage>) -> Unit,
    modifier: Modifier = Modifier,
    max: Int = 1,
    facing: CameraFacing = CameraFacing.Back,
    policy: DownscalePolicy = DownscalePolicy.Capture,
    picker: StapelImagePicker = LocalStapelImagePicker.current,
    camera: StapelCamera = LocalStapelCamera.current,
    label: String = stapelString(CoreUiStrings.AddPhoto),
    anchor: @Composable (open: (() -> Unit)?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val gallery = picker.rememberLauncher(max, onPicked)
    val takePhoto = rememberPhotoCapture(facing, policy, camera) { onPicked(listOfNotNull(it)) }
    val pickFromGallery = if (picker.available) gallery else null
    val open: (() -> Unit)? = when {
        takePhoto != null && pickFromGallery != null -> ({ expanded = true })
        takePhoto != null -> takePhoto
        else -> pickFromGallery
    }
    StapelImageSourceMenu(
        expanded = expanded,
        onDismiss = { expanded = false },
        onCamera = takePhoto,
        onGallery = pickFromGallery,
        modifier = modifier,
        label = label,
    ) { anchor(open) }
}
