package stapel.profiles.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.edit.ImageEditRenderer
import stapel.image.editor.EditablePicture
import stapel.image.editor.EditorMode
import stapel.image.editor.ImageConfirmOverlay
import stapel.image.editor.ImageEditorOptions
import stapel.image.editor.PictureLoad
import stapel.image.editor.rememberEditablePicture
import stapel.ui.LocalStapelImagePicker
import stapel.ui.StapelOverlay
import stapel.ui.StapelProgress
import stapel.ui.StapelTheme
import stapel.ui.stapelString
import stapel.wire.CallAccount
import stapel.wire.FilePart

/**
 * The avatar crop over the whole window (a `StapelOverlay`): [picture] opens in the editor's crop mode
 * with the avatar options (a square crop under a circle mask, wheel / pinch zoom and pan, no drawing), then
 * the preview with cancel and "Set as avatar", which exports the cropped picture at most 512 × 512
 * ([DownscalePolicy.Avatar]) through [renderer] and hands it to [onConfirm] as the file to upload. Platform back is the editor's (asking before discarding a change), then the preview's.
 *
 * @param picture the picked picture, decoded for editing (`rememberEditablePicture`).
 * @param renderer the platform export (`stapel-image-codec`'s `PlatformImageEditRenderer`).
 * @param onConfirm the cropped picture, to upload.
 * @param onCancel the person backed out: nothing is uploaded.
 */
@Composable
public fun AvatarCropOverlay(picture: EditablePicture, renderer: ImageEditRenderer, onConfirm: (FilePart) -> Unit, onCancel: () -> Unit) {
    StapelOverlay(onBack = null) {
        Box(Modifier.fillMaxSize().testTag(ProfilesTestTags.AVATAR_CROP)) {
            ImageConfirmOverlay(
                picture = picture,
                renderer = renderer,
                primaryLabel = stapelString(ProfilesUiStrings.AvatarSave),
                onConfirm = { edited -> edited.image.let { onConfirm(FilePart(it.fileName, it.contentType, it.size, it.open)) } },
                onCancel = onCancel,
                options = ImageEditorOptions.Avatar,
                policy = DownscalePolicy.Avatar,
                openEditor = EditorMode.Crop,
            )
        }
    }
}

/**
 * The avatar change: [content] gets the "Change avatar" action — through [picker], else through the app's
 * picture picker ([LocalStapelImagePicker], the one the chat's attach button uses), else null (no picker:
 * no avatar change). A picked file opens [AvatarCropOverlay] when there is a [renderer] and goes to
 * [onUpload] once cropped, else (no renderer, or a file this device cannot decode) goes to [onUpload] as
 * it was picked. Cancelling the crop uploads nothing. The picture is the [account]'s that was signed in when
 * the action was tapped, however long the picking and the crop take.
 */
@Composable
internal fun AvatarChange(
    picker: AvatarPicker?,
    renderer: ImageEditRenderer?,
    account: () -> CallAccount?,
    onUpload: (FilePart, CallAccount?) -> Unit,
    content: @Composable (onPick: (() -> Unit)?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val upload by rememberUpdatedState(onUpload)
    var cropping by remember { mutableStateOf<FilePart?>(null) }
    var whose by remember { mutableStateOf<CallAccount?>(null) }
    val take: (FilePart) -> Unit = { file -> if (renderer != null) cropping = file else upload(file, whose) }
    val images = LocalStapelImagePicker.current
    val open: (() -> Unit)? = when {
        picker != null -> fun() {
            scope.launch { picker.pick()?.let(take) }
        }
        images.available -> images.rememberLauncher(1) { picked ->
            picked.firstOrNull()?.source?.let { s -> take(FilePart(s.fileName, s.contentType, s.size, s.open)) }
        }
        else -> null
    }
    val pick: (() -> Unit)? = open?.let { start ->
        {
            whose = account()
            start()
        }
    }
    Box {
        content(pick)
        val file = cropping
        if (file != null && renderer != null) {
            AvatarCrop(file, renderer, onConfirm = { cropping = null; upload(it, whose) }, onCancel = { cropping = null })
        }
    }
}

@Composable
private fun AvatarCrop(file: FilePart, renderer: ImageEditRenderer, onConfirm: (FilePart) -> Unit, onCancel: () -> Unit) {
    val source = remember(file) { ImageSource(file.fileName, file.contentType, file.size, file.open) }
    when (val load = rememberEditablePicture(source, renderer)) {
        is PictureLoad.Ready -> AvatarCropOverlay(load.picture, renderer, onConfirm, onCancel)
        // This device cannot decode it: uploaded as it was picked, as without the crop.
        PictureLoad.Failed -> LaunchedEffect(file) { onConfirm(file) }
        PictureLoad.Loading -> StapelOverlay(onBack = null) {
            Box(Modifier.fillMaxSize().background(StapelTheme.colors.surface).testTag(ProfilesTestTags.AVATAR_CROP), contentAlignment = Alignment.Center) {
                StapelProgress()
            }
        }
    }
}
