package stapel.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import stapel.chat.presentation.ThreadIntent
import stapel.chat.upload.LocalPicture
import stapel.chat.upload.PictureEdit
import stapel.chat.upload.PictureToSend
import stapel.chat.upload.StagedPicture
import stapel.i18n.CoreUiStrings
import stapel.image.edit.ImageEditRenderer
import stapel.image.editor.EditablePicture
import stapel.image.editor.EditedPicture
import stapel.image.editor.EditorMode
import stapel.image.editor.ImageConfirmOverlay
import stapel.image.editor.PictureLoad
import stapel.image.editor.rememberEditablePicture
import stapel.ui.StapelOverlay
import stapel.ui.StapelProgress
import stapel.ui.StapelTheme
import stapel.ui.stapelString
import kotlin.io.encoding.Base64

/**
 * The platform export the chat's picture preview and editor run on (`stapel-image-codec`'s
 * `PlatformImageEditRenderer`, bound by the app's `imageCodecModule()`; `ChatBrick` provides the graph's).
 * Null (the default): no preview, no editor — a pick is staged at once and a staged picture is not
 * tappable, exactly as without the editor.
 */
public val LocalChatImageEditRenderer: ProvidableCompositionLocal<ImageEditRenderer?> = staticCompositionLocalOf { null }

/** The long side of the local preview drawn for an edited picture (thumbnail and pending bubble). */
private const val EDITED_PREVIEW_LONG_EDGE: Int = 512

/**
 * The thread's picture preview: closed, open on a picture just picked (confirm = send), or open on a
 * staged picture (confirm = keep the edit). Hoisted like a scroll state ([ThreadScreen]'s
 * `pictureConfirm`), so a host or a story can open it; [rememberChatPictureConfirmState] makes one.
 * The preview always starts from the pristine pick with the stored edit, never from an exported file.
 */
@Stable
public class ChatPictureConfirmState {
    internal var target: ConfirmTarget? by mutableStateOf(null)
        private set

    /** Whether the preview is open. */
    public val isOpen: Boolean get() = target != null

    /**
     * Opens the preview on [picture], just picked: confirming stages it and sends the composer.
     *
     * @param loaded the picture already decoded for editing; null = decoded through the renderer.
     */
    public fun openPicked(picture: PictureToSend, loaded: EditablePicture? = null) {
        target = ConfirmTarget(null, picture.pristine, picture.edited?.edit, null, loaded)
    }

    /**
     * Opens the preview on staged picture [staged] (its pristine pick with its stored edit, in the editor
     * in [editor] mode when given): confirming a change replaces it in the queue, an unchanged confirm
     * does nothing. False (and nothing opens) when the queue does not keep the picture
     * ([StagedPicture.picked] is null).
     *
     * @param loaded the pristine pick already decoded for editing; null = decoded through the renderer.
     */
    public fun openStaged(staged: StagedPicture, loaded: EditablePicture? = null, editor: EditorMode? = null): Boolean {
        val picked = staged.picked ?: return false
        target = ConfirmTarget(staged.id, picked.pristine, picked.edited?.edit, editor, loaded)
        return true
    }

    /** Closes the preview without changing anything. */
    public fun close() {
        target = null
    }
}

/** A remembered [ChatPictureConfirmState] (closed). */
@Composable
public fun rememberChatPictureConfirmState(): ChatPictureConfirmState = remember { ChatPictureConfirmState() }

/**
 * What the preview is open on.
 *
 * @property stagedId the staged picture being re-edited, or null for a fresh pick.
 * @property pristine the pick as it was picked.
 * @property edit the stored edit (null: none yet).
 * @property editor open straight in the editor in this mode.
 * @property loaded the pristine pick decoded for editing, when the opener had it.
 */
internal class ConfirmTarget(
    val stagedId: Long?,
    val pristine: PictureToSend,
    val edit: stapel.image.edit.ImageEdit?,
    val editor: EditorMode?,
    val loaded: EditablePicture?,
)

/**
 * The picture preview over the whole window (a `StapelOverlay`: both panes and the chrome under the
 * app shell, the thread screen when hosted bare): the picture large, back, crop and draw, cancel and the
 * primary action ("Send" for a fresh pick, "Done" for a staged one). Platform back is the editor's and the
 * preview's own (the editor asks before discarding changes), so the overlay itself takes none.
 */
@Composable
internal fun PictureConfirm(state: ChatPictureConfirmState, renderer: ImageEditRenderer, scope: CoroutineScope, onIntent: (ThreadIntent) -> Unit) {
    val target = state.target ?: return
    key(target) {
        StapelOverlay(onBack = null) {
            Box(Modifier.fillMaxSize().testTag(ChatTestTags.PICTURE_CONFIRM)) {
                val load = if (target.loaded != null) PictureLoad.Ready(target.loaded) else rememberEditablePicture(target.pristine.source, renderer)
                when (load) {
                    is PictureLoad.Ready -> ImageConfirmOverlay(
                        picture = load.picture,
                        renderer = renderer,
                        primaryLabel = stapelString(if (target.stagedId == null) ChatStrings.ComposerSend else CoreUiStrings.Done),
                        onConfirm = { result ->
                            state.close()
                            scope.launch { confirmed(target, result, renderer, onIntent) }
                        },
                        onCancel = state::close,
                        initialEdit = target.edit,
                        openEditor = target.editor,
                    )
                    // This device cannot decode it: a fresh pick goes as it is, a staged one stays as it is.
                    PictureLoad.Failed -> LaunchedEffect(target) {
                        if (target.stagedId == null) onIntent(ThreadIntent.AttachAndSend(listOf(target.pristine)))
                        state.close()
                    }
                    PictureLoad.Loading -> Box(Modifier.fillMaxSize().background(StapelTheme.colors.surface), contentAlignment = Alignment.Center) {
                        StapelProgress()
                    }
                }
            }
        }
    }
}

/** Hands a confirmed preview to the presenter: a fresh pick is sent; a staged one is replaced only when its edit changed. */
private suspend fun confirmed(target: ConfirmTarget, result: EditedPicture, renderer: ImageEditRenderer, onIntent: (ThreadIntent) -> Unit) {
    val id = target.stagedId
    if (id != null) {
        val changed = if (target.edit == null) !result.edit.isEmpty else result.edit != target.edit
        if (!changed) return
    }
    val picture = if (result.edit.isEmpty) target.pristine else PictureToSend(result.image, editedPreview(result, renderer), PictureEdit(target.pristine, result.edit))
    onIntent(if (id == null) ThreadIntent.AttachAndSend(listOf(picture)) else ThreadIntent.ReplaceUpload(id, picture))
}

/**
 * What this device draws for an edited picture until the server's exists: a small copy of the export as
 * an inline `data:` URI (the edit is flattened into it; the app's image loader and the inline placeholder
 * both draw it). Without one, a neutral box of the export's size.
 */
private suspend fun editedPreview(result: EditedPicture, renderer: ImageEditRenderer): LocalPicture = try {
    val copy = renderer.workingCopy(result.image, EDITED_PREVIEW_LONG_EDGE)
    if (copy == null) {
        LocalPicture()
    } else {
        LocalPicture("data:${copy.format.mime};base64,${Base64.encode(copy.bytes)}", copy.display.width, copy.display.height)
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    LocalPicture()
}
