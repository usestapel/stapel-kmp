package stapel.image.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import stapel.i18n.CoreUiStrings
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.PreparedImage
import stapel.image.edit.ImageEdit
import stapel.image.edit.ImageEditRenderer
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelIconButton
import stapel.ui.StapelIconIds
import stapel.ui.StapelTheme
import stapel.ui.StapelTone
import stapel.ui.skin.ButtonVariant
import stapel.ui.stapelString

/**
 * What the confirm overlay hands back.
 *
 * @property original the pristine source (keep it: re-opening the editor starts from it with [edit]).
 * @property edit the edit; [ImageEdit.isEmpty] when nothing was changed.
 * @property prepared the export: the original untouched for an empty edit, else the edited picture
 *   encoded once inside the upload box.
 */
@Immutable
public class EditedPicture(public val original: ImageSource, public val edit: ImageEdit, public val prepared: PreparedImage) {
    /** The file to send, as an [ImageSource] (what an upload queue takes). */
    public val image: ImageSource
        get() = ImageSource(prepared.fileName, prepared.contentType, prepared.size, prepared.open)

    /** Debug form. */
    override fun toString(): String = "EditedPicture(${original.fileName}, $edit, $prepared)"
}

/** Test tags of the confirm overlay. */
public object ImageConfirmTags {
    /** The primary action. */
    public const val PRIMARY: String = "stapel.image_confirm.primary"

    /** The crop button. */
    public const val CROP: String = "stapel.image_confirm.crop"

    /** The draw button. */
    public const val ANNOTATE: String = "stapel.image_confirm.annotate"

    /** The back button. */
    public const val BACK: String = "stapel.image_confirm.back"
}

/**
 * [picture] with [edit] applied, fitted into the composable's box and centred — drawn by the same
 * plan and ops the exporter runs.
 */
@Composable
public fun EditedPicturePreview(picture: EditablePicture, edit: ImageEdit, contentDescription: String?, modifier: Modifier = Modifier) {
    val measurer = rememberMarkTextMeasurer()
    val inset = with(LocalDensity.current) { 8.dp.toPx() }
    Canvas(modifier.semantics { if (contentDescription != null) this.contentDescription = contentDescription }) {
        val vp = EditorViewport(edit.region, size.width, size.height, inset)
        drawEdited(picture.bitmap, edit, vp.region, vp.left, vp.top, vp.scale, measurer)
    }
}

/**
 * The preview before a picture is sent: the picture with its edit, a back button, crop and draw
 * buttons that open [ImageEditor] (always on the pristine source with the current edit applied, so
 * a crop can be widened again and nothing is encoded twice), a cancel button and the primary action
 * ([primaryLabel], e.g. "Send"). The primary action exports through [renderer] ([policy]: the upload
 * box) and hands back an [EditedPicture]; while it runs the button is busy. Platform back closes the
 * open editor first, then the overlay.
 *
 * @param picture the picture (see [rememberEditablePicture]).
 * @param renderer the platform export (`stapel-image-codec`'s `PlatformImageEditRenderer`).
 * @param primaryLabel the primary action's label.
 * @param onConfirm the picture to send.
 * @param onCancel the person backed out.
 * @param initialEdit the edit to start from (a re-opened picture); null = a fresh start.
 * @param options editor options ([ImageEditorOptions.Avatar] for an avatar: square crop, circle guide).
 * @param openEditor open straight in the editor in this mode (for a host that skips the preview).
 */
@Composable
public fun ImageConfirmOverlay(
    picture: EditablePicture,
    renderer: ImageEditRenderer,
    primaryLabel: String,
    onConfirm: (EditedPicture) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    initialEdit: ImageEdit? = null,
    options: ImageEditorOptions = ImageEditorOptions(),
    policy: DownscalePolicy = DownscalePolicy.FullHd,
    openEditor: EditorMode? = null,
) {
    var edit by remember(picture) { mutableStateOf(initialEdit ?: options.startEdit(picture.display)) }
    var editing by remember(picture) { mutableStateOf(openEditor) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val mode = editing
    if (mode != null) {
        val editorOptions = remember(options, mode) {
            ImageEditorOptions(mode, options.aspect, options.circleGuide, options.tools, options.historyLimit)
        }
        val state = rememberImageEditorState(picture.display, edit, editorOptions)
        ImageEditor(
            picture.bitmap, state, modifier = modifier,
            onCancel = { editing = null },
            onDone = {
                edit = it
                editing = null
            },
        )
        return
    }
    val colors = StapelTheme.colors
    val backdrop = if (colors.text.luminance() < colors.surface.luminance()) colors.text else colors.surface
    if (LocalNavigationEventDispatcherOwner.current != null) {
        val back = rememberNavigationEventState(NavigationEventInfo.None)
        NavigationBackHandler(state = back, isBackEnabled = !busy, onBackCompleted = { onCancel() })
    }
    Column(modifier.fillMaxSize().background(colors.surface).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            StapelIconButton(
                StapelIconIds.ArrowBack, stapelString(CoreUiStrings.Back), onCancel, enabled = !busy, testTag = ImageConfirmTags.BACK,
                event = ImageEditorEvents.PreviewCancelled.with("via" to "back"),
            )
            Spacer(Modifier.weight(1f))
            StapelIconButton(
                ImageEditorIconIds.Crop, editorString(ImageEditorStrings.Crop), { editing = EditorMode.Crop }, enabled = !busy, testTag = ImageConfirmTags.CROP,
                event = ImageEditorEvents.PreviewEditorOpened.with("mode" to "crop"),
            )
            if (options.tools.isNotEmpty()) {
                StapelIconButton(
                    ImageEditorIconIds.Pencil, editorString(ImageEditorStrings.Annotate), { editing = EditorMode.Draw }, enabled = !busy, testTag = ImageConfirmTags.ANNOTATE,
                    event = ImageEditorEvents.PreviewEditorOpened.with("mode" to "draw"),
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(backdrop)) {
            EditedPicturePreview(picture, edit, editorString(ImageEditorStrings.Preview), Modifier.fillMaxSize())
        }
        if (failed) {
            StapelBanner(StapelTone.Error, editorString(ImageEditorStrings.PrepareFailed), Modifier.fillMaxWidth().padding(8.dp))
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StapelButton(
                stapelString(CoreUiStrings.Cancel), onCancel, variant = ButtonVariant.Text, enabled = !busy,
                event = ImageEditorEvents.PreviewCancelled.with("via" to "cancel"),
            )
            StapelButton(
                primaryLabel,
                {
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            val prepared = renderer.render(picture.source, edit, policy)
                            busy = false
                            onConfirm(EditedPicture(picture.source, edit, prepared))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            busy = false
                            failed = true
                        }
                    }
                },
                loading = busy,
                testTag = ImageConfirmTags.PRIMARY,
                event = ImageEditorEvents.PreviewConfirmed,
            )
        }
    }
}
