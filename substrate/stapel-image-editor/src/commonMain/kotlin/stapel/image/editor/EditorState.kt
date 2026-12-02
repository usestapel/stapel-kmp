package stapel.image.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import stapel.image.PixelSize
import stapel.image.edit.CropHandle
import stapel.image.edit.EditColor
import stapel.image.edit.EditGeometry
import stapel.image.edit.EditPoint
import stapel.image.edit.EditRect
import stapel.image.edit.EditShape
import stapel.image.edit.EditThickness
import stapel.image.edit.EditTool
import stapel.image.edit.ImageEdit
import stapel.image.edit.centeredAspectCrop
import stapel.image.edit.fontSizeFor
import stapel.image.edit.fullCrop
import stapel.image.edit.isFullFrame
import stapel.image.edit.lineWidthFor
import stapel.image.edit.mirroredHorizontally
import stapel.image.edit.mirroredVertically
import stapel.image.edit.moveCrop
import stapel.image.edit.resizeCrop
import stapel.image.edit.resizeCropLocked
import stapel.image.edit.rotatedClockwise
import stapel.image.edit.rotatedCounterClockwise
import stapel.image.edit.shapeFor
import stapel.image.edit.shapesOutside
import kotlin.math.abs

/** What the editor is doing. */
public enum class EditorMode {
    /** Marking the picture up (the crop is applied: only the kept part shows). */
    Draw,

    /** Framing, turning and flipping (the whole frame shows, the crop as a frame over it). */
    Crop,
}

/**
 * How an editor is set up.
 *
 * @property initialMode the mode it opens in.
 * @property aspect a fixed crop aspect (width / height; 1 for an avatar), or null for a free crop.
 *   With one, the editor opens with the largest centred crop of that aspect and keeps it.
 * @property circleGuide draw a circle inscribed in the crop (an avatar shows round).
 * @property tools the drawing tools offered, in toolbar order; empty = crop only.
 * @property historyLimit the most undo steps kept.
 */
@Immutable
public class ImageEditorOptions(
    public val initialMode: EditorMode = EditorMode.Draw,
    public val aspect: Float? = null,
    public val circleGuide: Boolean = false,
    public val tools: List<EditTool> = EditTool.entries,
    public val historyLimit: Int = EditHistory.DEFAULT_LIMIT,
) {
    /** The edit an editor starts from on a fresh picture of [display]: empty, or the centred crop of [aspect]. */
    public fun startEdit(display: PixelSize): ImageEdit {
        val base = ImageEdit(display)
        val a = aspect ?: return base
        return base.copy(crop = centeredAspectCrop(base.frame, a).takeUnless { isFullFrame(it, base.frame) })
    }

    /** Defaults. */
    public companion object {
        /** An avatar: crop mode, a square crop with a circle guide, no drawing tools. */
        public val Avatar: ImageEditorOptions = ImageEditorOptions(EditorMode.Crop, aspect = 1f, circleGuide = true, tools = emptyList())
    }
}

/**
 * The editor's state: the edit with its bounded undo / redo history, the mode, the tool, colour and
 * thickness, the canvas zoom and the gesture in progress. Hoisted so a host can read [edit] and
 * [hasChanges]; created by [rememberImageEditorState].
 *
 * @property display the picture's upright size at full resolution.
 * @property options how the editor is set up.
 */
@Stable
public class ImageEditorState(
    public val display: PixelSize,
    initial: ImageEdit,
    public val options: ImageEditorOptions = ImageEditorOptions(),
) {
    private val opened: ImageEdit = initial
    private val history = EditHistory(initial, options.historyLimit)

    /** The edit as it stands. */
    public var edit: ImageEdit by mutableStateOf(initial)
        private set

    /** Whether there is a step to undo. */
    public var canUndo: Boolean by mutableStateOf(false)
        private set

    /** Whether there is a step to redo. */
    public var canRedo: Boolean by mutableStateOf(false)
        private set

    /** The mode. */
    public var mode: EditorMode by mutableStateOf(options.initialMode)

    /** The drawing tool. */
    public var tool: EditTool by mutableStateOf(options.tools.firstOrNull() ?: EditTool.Pencil)

    /** The colour of new marks. */
    public var color: EditColor by mutableStateOf(EditGeometry.PALETTE.first())

    /** The thickness of new marks (and the size of new text). */
    public var thickness: EditThickness by mutableStateOf(EditThickness.Medium)

    /** Canvas zoom (1 = fitted). */
    public var zoom: Float by mutableStateOf(1f)
        internal set

    /** Canvas pan, x, in pixels. */
    public var panX: Float by mutableStateOf(0f)
        internal set

    /** Canvas pan, y, in pixels. */
    public var panY: Float by mutableStateOf(0f)
        internal set

    /** The points of the stroke being drawn, in frame pixels. */
    internal var stroke: List<EditPoint> by mutableStateOf(emptyList())

    /** Where the text being typed goes; null = no text dialog. */
    public var textAt: EditPoint? by mutableStateOf(null)
        private set

    /** The crop while a crop gesture runs (committed to the history when it ends). */
    internal var cropDraft: EditRect? by mutableStateOf(null)

    /** Whether the discard confirmation shows. */
    public var confirmingDiscard: Boolean by mutableStateOf(false)
        internal set

    /** Whether the edit differs from the one the editor opened with. */
    public val hasChanges: Boolean get() = edit != opened

    /** The crop as shown in crop mode (the whole frame when there is none). */
    public val shownCrop: EditRect get() = cropDraft ?: edit.crop ?: fullCrop(edit.frame)

    /** Whether some marks lie outside the crop (they would be cut off). */
    public val marksOutside: Boolean get() = shapesOutside(edit.shapes, shownCrop)

    /** Line width of a new mark on this picture. */
    public val lineWidth: Float get() = lineWidthFor(thickness, edit.frame)

    /** Font size of new text on this picture. */
    public val fontSize: Float get() = fontSizeFor(thickness, edit.frame)

    /** Records [next] as a step (equal edits record nothing). */
    public fun apply(next: ImageEdit) {
        history.push(next)
        sync()
    }

    /** One step back. */
    public fun undo() {
        history.undo()
        sync()
    }

    /** One step forward again. */
    public fun redo() {
        history.redo()
        sync()
    }

    /** Back to a fresh start ([ImageEditorOptions.startEdit]), as one undoable step. */
    public fun reset() {
        apply(options.startEdit(display))
        resetView()
    }

    /** Turns the picture a quarter counter-clockwise. */
    public fun rotateLeft(): Unit = apply(keepAspect(edit.rotatedCounterClockwise()))

    /** Turns the picture a quarter clockwise. */
    public fun rotateRight(): Unit = apply(keepAspect(edit.rotatedClockwise()))

    /** Flips the picture left to right. */
    public fun flipHorizontal(): Unit = apply(edit.mirroredHorizontally())

    /** Flips the picture top to bottom. */
    public fun flipVertical(): Unit = apply(edit.mirroredVertically())

    /** Switches mode; the view goes back to fitted. */
    public fun switchMode(to: EditorMode) {
        if (mode == to) return
        mode = to
        resetView()
    }

    /** Opens the text dialog for a label at [at] (frame pixels). */
    public fun openText(at: EditPoint) {
        textAt = at
    }

    /** Adds [text] at the open dialog's point (nothing when blank) and closes the dialog. */
    public fun commitText(text: String) {
        val at = textAt ?: return
        textAt = null
        if (text.isBlank()) return
        apply(edit.copy(shapes = edit.shapes + EditShape.Text(color, fontSize, at, text.trimEnd())))
    }

    /** Closes the text dialog without adding anything. */
    public fun cancelText() {
        textAt = null
    }

    /** The shape of the stroke being drawn, or null. */
    public val strokeShape: EditShape? get() = if (stroke.size < 2) null else shapeFor(tool, color, lineWidth, stroke)

    internal fun strokeStart(p: EditPoint) {
        stroke = listOf(p)
    }

    internal fun strokeTo(p: EditPoint, minStep: Float) {
        val last = stroke.lastOrNull() ?: return
        if (abs(p.x - last.x) < minStep && abs(p.y - last.y) < minStep) return
        stroke = if (tool == EditTool.Pencil) stroke + p else listOf(stroke.first(), p)
    }

    internal fun strokeEnd() {
        val shape = strokeShape
        stroke = emptyList()
        if (shape != null) apply(edit.copy(shapes = edit.shapes + shape))
    }

    internal fun strokeCancel() {
        stroke = emptyList()
    }

    internal fun cropDrag(handle: CropHandle, from: EditPoint, to: EditPoint, startCrop: EditRect) {
        val frame = edit.frame
        val aspect = options.aspect
        cropDraft = when (handle) {
            CropHandle.Inside -> moveCrop(startCrop, to.x - from.x, to.y - from.y, frame)
            else -> if (aspect != null) resizeCropLocked(startCrop, handle, to, frame, aspect) else resizeCrop(startCrop, handle, to, frame)
        }
    }

    internal fun cropEnd() {
        val draft = cropDraft ?: return
        cropDraft = null
        apply(edit.copy(crop = draft.takeUnless { isFullFrame(it, edit.frame) }))
    }

    internal fun cropCancel() {
        cropDraft = null
    }

    internal fun resetView() {
        zoom = 1f
        panX = 0f
        panY = 0f
    }

    private fun keepAspect(turned: ImageEdit): ImageEdit {
        val aspect = options.aspect ?: return turned
        val crop = turned.crop ?: return turned.copy(crop = centeredAspectCrop(turned.frame, aspect).takeUnless { isFullFrame(it, turned.frame) })
        return if (abs(crop.width / crop.height - aspect) < 0.01f) turned else turned.copy(crop = centeredAspectCrop(turned.frame, aspect))
    }

    private fun sync() {
        edit = history.present
        canUndo = history.canUndo
        canRedo = history.canRedo
    }
}

/**
 * An editor state for a picture of [display], starting from [initial] (a previous edit of the same
 * picture: re-opening starts from the pristine source with it applied) or a fresh start.
 */
@Composable
public fun rememberImageEditorState(
    display: PixelSize,
    initial: ImageEdit? = null,
    options: ImageEditorOptions = ImageEditorOptions(),
): ImageEditorState = remember(display, initial, options) {
    ImageEditorState(display, initial ?: options.startEdit(display), options)
}
