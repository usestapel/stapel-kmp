@file:Suppress("DEPRECATION") // unmarked Untracked/FlowStep and event-less text fields stay until this code declares marks (UI canon adoption)

package stapel.image.editor

import kotlin.math.pow
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Path
import stapel.runtime.Untracked
import stapel.ui.tracked
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import stapel.i18n.CoreUiStrings
import stapel.image.edit.EditGeometry
import stapel.image.edit.EditPoint
import stapel.image.edit.EditRect
import stapel.image.edit.EditThickness
import stapel.image.edit.EditTool
import stapel.image.edit.ImageEdit
import stapel.image.edit.cropHandleAt
import stapel.image.edit.grabRadius
import stapel.ui.ConfirmDialog
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelDialog
import stapel.ui.StapelIcon
import stapel.ui.StapelIconButton
import stapel.ui.StapelIconIds
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.StapelTone
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.TextFieldKind
import stapel.ui.stapelString
import kotlin.math.abs
import kotlin.math.hypot
import stapel.ui.skin.optionalTestTag

/** Test tags of the editor's parts. */
public object ImageEditorTags {
    /** The picture canvas (gestures land here). */
    public const val CANVAS: String = "stapel.image_editor.canvas"

    /** The done button. */
    public const val DONE: String = "stapel.image_editor.done"

    /** The cancel button. */
    public const val CANCEL: String = "stapel.image_editor.cancel"

    /** The undo button. */
    public const val UNDO: String = "stapel.image_editor.undo"

    /** The redo button. */
    public const val REDO: String = "stapel.image_editor.redo"
}

/**
 * The picture editor, full screen: in draw mode a pencil, an arrow, a line, a rectangle and text in
 * six colours and three thicknesses; in crop mode a crop frame (corners and the inside drag; 44 dp
 * grab targets; thirds lines; the outside dimmed; an optional fixed aspect and circle guide),
 * quarter turns and flips. Undo / redo over a bounded history, reset, cancel and done. One finger
 * draws or drags the crop; two fingers zoom (1–6×) and pan, and a stroke a second finger joins is
 * dropped. Back and cancel ask before discarding changes. Every control goes through the skin's
 * slots (icon button, button, dialog, text field, banner), so the app's skin applies.
 *
 * The canvas draws [picture] and the marks with stapel-image's plan and op list, the same ones the
 * platform exporter executes ([stapel.image.edit.ImageEditRenderer]), so what is seen is what is sent.
 *
 * @param picture the upright working copy of the picture (any resolution).
 * @param state the editor state ([rememberImageEditorState] with the picture's full upright size).
 * @param onCancel the person left without keeping the changes.
 * @param onDone the person kept [ImageEdit]: apply it to the pristine source to export.
 */
@Composable
public fun ImageEditor(
    picture: ImageBitmap,
    state: ImageEditorState,
    onCancel: () -> Unit,
    onDone: (ImageEdit) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StapelTheme.colors
    val backdrop = if (colors.text.luminance() < colors.surface.luminance()) colors.text else colors.surface
    val cancel = { if (state.hasChanges) state.confirmingDiscard = true else onCancel() }
    if (LocalNavigationEventDispatcherOwner.current != null) {
        val back = rememberNavigationEventState(NavigationEventInfo.None)
        NavigationBackHandler(state = back, isBackEnabled = true, onBackCompleted = { cancel() })
    }
    Column(
        modifier
            .fillMaxSize()
            .background(colors.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        TopBar(state, cancel, onDone)
        Box(Modifier.weight(1f).fillMaxWidth().background(backdrop)) {
            EditorCanvas(picture, state, Modifier.fillMaxSize())
        }
        if (state.mode == EditorMode.Crop && state.marksOutside) {
            StapelBanner(StapelTone.Warning, editorString(ImageEditorStrings.MarksOutside), Modifier.fillMaxWidth().padding(8.dp))
        }
        if (state.mode == EditorMode.Draw) DrawBar(state) else CropBar(state)
    }
    state.textAt?.let { TextDialog(state) }
    if (state.confirmingDiscard) {
        ConfirmDialog(
            title = editorString(ImageEditorStrings.DiscardTitle),
            message = editorString(ImageEditorStrings.DiscardMessage),
            confirmLabel = editorString(ImageEditorStrings.Discard),
            cancelLabel = editorString(ImageEditorStrings.KeepEditing),
            danger = true,
            event = ImageEditorEvents.Discarded,
            onConfirm = {
                state.confirmingDiscard = false
                onCancel()
            },
            onDismiss = { state.confirmingDiscard = false },
        )
    }
}

@Composable
private fun TopBar(state: ImageEditorState, cancel: () -> Unit, onDone: (ImageEdit) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StapelIconButton(StapelIconIds.Close, stapelString(CoreUiStrings.Cancel), cancel, testTag = ImageEditorTags.CANCEL, event = ImageEditorEvents.Cancelled)
        Spacer(Modifier.weight(1f))
        StapelIconButton(ImageEditorIconIds.Undo, editorString(ImageEditorStrings.Undo), { state.undo() }, enabled = state.canUndo, testTag = ImageEditorTags.UNDO, event = ImageEditorEvents.Undone)
        StapelIconButton(ImageEditorIconIds.Redo, editorString(ImageEditorStrings.Redo), { state.redo() }, enabled = state.canRedo, testTag = ImageEditorTags.REDO, event = ImageEditorEvents.Redone)
        StapelIconButton(
            ImageEditorIconIds.Reset, editorString(ImageEditorStrings.Reset), { state.reset() },
            enabled = state.edit != state.options.startEdit(state.display),
            event = ImageEditorEvents.Reset,
        )
        Spacer(Modifier.weight(1f))
        StapelButton(stapelString(CoreUiStrings.Done), { onDone(state.edit) }, variant = ButtonVariant.Primary, testTag = ImageEditorTags.DONE, event = ImageEditorEvents.Done)
    }
}

@Composable
private fun Selectable(selected: Boolean, content: @Composable () -> Unit) {
    val colors = StapelTheme.colors
    Box(
        Modifier
            .clip(CircleShape)
            .background(if (selected) colors.brandSubtle else Color.Transparent)
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) { content() }
}

private fun toolIcon(tool: EditTool): StapelIcon = when (tool) {
    EditTool.Pencil -> ImageEditorIconIds.Pencil
    EditTool.Arrow -> ImageEditorIconIds.Arrow
    EditTool.Line -> ImageEditorIconIds.Line
    EditTool.Rect -> ImageEditorIconIds.Rect
    EditTool.Text -> ImageEditorIconIds.Text
}

@Composable
private fun toolName(tool: EditTool): String = editorString(
    when (tool) {
        EditTool.Pencil -> ImageEditorStrings.ToolPencil
        EditTool.Arrow -> ImageEditorStrings.ToolArrow
        EditTool.Line -> ImageEditorStrings.ToolLine
        EditTool.Rect -> ImageEditorStrings.ToolRect
        EditTool.Text -> ImageEditorStrings.ToolText
    },
)

private val COLOR_NAMES = listOf(
    ImageEditorStrings.ColorRed, ImageEditorStrings.ColorOrange, ImageEditorStrings.ColorGreen,
    ImageEditorStrings.ColorBlue, ImageEditorStrings.ColorWhite, ImageEditorStrings.ColorBlack,
)

@Composable
private fun DrawBar(state: ImageEditorState) {
    val colors = StapelTheme.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (tool in state.options.tools) {
                Selectable(state.tool == tool) {
                    StapelIconButton(
                        toolIcon(tool), toolName(tool), { state.tool = tool }, testTag = "stapel.image_editor.tool.${tool.wire}",
                        event = ImageEditorEvents.ToolSelected.with("tool" to tool.wire),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            StapelIconButton(ImageEditorIconIds.Crop, editorString(ImageEditorStrings.CropMode), { state.switchMode(EditorMode.Crop) }, testTag = "stapel.image_editor.mode.crop",
                event = ImageEditorEvents.ModeSwitched.with("mode" to "crop"),
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EditGeometry.PALETTE.forEachIndexed { i, c ->
                val name = editorString(COLOR_NAMES[i])
                val selected = state.color == c
                Box(
                    Modifier
                        .sizeIn(minWidth = 40.dp, minHeight = 44.dp)
                        .clickable(role = Role.RadioButton, onClickLabel = name, onClick = tracked(ImageEditorEvents.ColorPicked.with("index" to i.toString())) { state.color = c })
                        .semantics {
                            contentDescription = name
                            this.selected = selected
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(if (selected) 30.dp else 26.dp)
                            .clip(CircleShape)
                            .background(c.toColor())
                            .border(if (selected) 3.dp else 1.dp, if (selected) colors.brand else colors.border, CircleShape),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            for (t in EditThickness.entries) {
                val name = editorString(
                    when (t) {
                        EditThickness.Thin -> ImageEditorStrings.Thin
                        EditThickness.Medium -> ImageEditorStrings.Medium
                        EditThickness.Bold -> ImageEditorStrings.Bold
                    },
                )
                val selected = state.thickness == t
                Box(
                    Modifier
                        .sizeIn(minWidth = 40.dp, minHeight = 44.dp)
                        .clip(CircleShape)
                        .background(if (selected) colors.brandSubtle else Color.Transparent)
                        .clickable(
                            role = Role.RadioButton,
                            onClickLabel = name,
                            onClick = tracked(ImageEditorEvents.ThicknessPicked.with("thickness" to t.name.lowercase())) { state.thickness = t },
                        )
                        .semantics {
                            contentDescription = name
                            this.selected = selected
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val dot = when (t) {
                        EditThickness.Thin -> 5.dp
                        EditThickness.Medium -> 9.dp
                        EditThickness.Bold -> 14.dp
                    }
                    Box(Modifier.size(dot).clip(CircleShape).background(colors.text))
                }
            }
        }
    }
}

@Composable
private fun CropBar(state: ImageEditorState) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StapelIconButton(ImageEditorIconIds.RotateLeft, editorString(ImageEditorStrings.RotateLeft), { state.rotateLeft() }, testTag = "stapel.image_editor.rotate.left",
            event = ImageEditorEvents.Rotated.with("direction" to "left"),
        )
        StapelIconButton(ImageEditorIconIds.RotateRight, editorString(ImageEditorStrings.RotateRight), { state.rotateRight() }, testTag = "stapel.image_editor.rotate.right",
            event = ImageEditorEvents.Rotated.with("direction" to "right"),
        )
        StapelIconButton(ImageEditorIconIds.FlipHorizontal, editorString(ImageEditorStrings.FlipHorizontal), { state.flipHorizontal() },
            event = ImageEditorEvents.Flipped.with("axis" to "horizontal"),
        )
        StapelIconButton(ImageEditorIconIds.FlipVertical, editorString(ImageEditorStrings.FlipVertical), { state.flipVertical() },
            event = ImageEditorEvents.Flipped.with("axis" to "vertical"),
        )
        if (state.options.tools.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            StapelIconButton(ImageEditorIconIds.Pencil, editorString(ImageEditorStrings.DrawMode), { state.switchMode(EditorMode.Draw) }, testTag = "stapel.image_editor.mode.draw",
                event = ImageEditorEvents.ModeSwitched.with("mode" to "draw"),
            )
        }
    }
}

@Composable
private fun TextDialog(state: ImageEditorState) {
    val field = rememberTextFieldState()
    StapelDialog(
        onDismiss = { state.cancelText() },
        dismissLabel = stapelString(CoreUiStrings.Cancel),
        title = editorString(ImageEditorStrings.TextTitle),
        footer = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StapelButton(
                    stapelString(CoreUiStrings.Cancel), { state.cancelText() }, variant = ButtonVariant.Text,
                    event = Untracked("closes the text dialog without a mark: a dismissal"),
                )
                StapelButton(
                    editorString(ImageEditorStrings.TextAdd), { state.commitText(field.text.toString()) }, testTag = "stapel.image_editor.text.add",
                    event = ImageEditorEvents.TextAdded,
                )
            }
        },
    ) {
        StapelTextField(
            field, editorString(ImageEditorStrings.TextLabel), Modifier.fillMaxWidth(),
            kind = TextFieldKind.Multiline, minLines = 2, maxLines = 5, testTag = "stapel.image_editor.text.field",
        )
    }
}

/** The inset around the picture at zoom 1, in dp: room for the crop handles. */
private val CANVAS_INSET = 16.dp

/** The viewport of [state] in a box of [size] pixels. */
internal fun viewportOf(state: ImageEditorState, width: Float, height: Float, inset: Float): EditorViewport {
    val edit = state.edit
    val region = if (state.mode == EditorMode.Crop) EditRect(0f, 0f, edit.frame.width.toFloat(), edit.frame.height.toFloat()) else edit.region
    return EditorViewport(region, width, height, inset, state.zoom, state.panX, state.panY)
}

@Composable
private fun EditorCanvas(picture: ImageBitmap, state: ImageEditorState, modifier: Modifier) {
    val measurer = rememberMarkTextMeasurer()
    val density = LocalDensity.current.density
    val inset = with(LocalDensity.current) { CANVAS_INSET.toPx() }
    val name = editorString(ImageEditorStrings.Canvas)
    val modeName = editorString(if (state.mode == EditorMode.Crop) ImageEditorStrings.CropMode else ImageEditorStrings.DrawMode)
    Canvas(
        modifier
            .optionalTestTag(ImageEditorTags.CANVAS)
            .semantics {
                contentDescription = name
                stateDescription = modeName
            }
            .pointerInput(state, state.mode, density, inset) { editorGestures(state, density, inset) }
            .pointerInput(state, inset) { wheelZoom(state, inset) },
    ) {
        val vp = viewportOf(state, size.width, size.height, inset)
        drawEditorPicture(picture, state, vp, measurer)
    }
}

internal fun DrawScope.drawEditorPicture(picture: ImageBitmap, state: ImageEditorState, vp: EditorViewport, measurer: TextMeasurer) {
    val edit = state.edit
    val extra = listOfNotNull(state.strokeShape)
    drawEdited(picture, edit, vp.region, vp.left, vp.top, vp.scale, measurer, extra)
    if (state.mode == EditorMode.Crop) drawCropFrame(state, vp)
}

/**
 * The crop frame's inks. They are drawn over the picture being edited, never over a theme surface, so
 * they do not follow the theme: light guides on a shaded picture read the same in both modes.
 */
private object PhotoInk {
    // Over the photo, not a theme surface: theme roles would vanish on a dark picture in the dark theme.
    @Suppress("StapelRawColor")
    val Light: Color = Color.White

    // The shade over the cut-away part of the photo, the same in both themes.
    @Suppress("StapelRawColor")
    val Shade: Color = Color.Black
}

private fun DrawScope.drawCropFrame(state: ImageEditorState, vp: EditorViewport) {
    val crop = state.shownCrop
    val tl = vp.toScreen(EditPoint(crop.x, crop.y))
    val br = vp.toScreen(EditPoint(crop.right, crop.bottom))
    val picL = vp.left
    val picT = vp.top
    val picR = vp.left + vp.region.width * vp.scale
    val picB = vp.top + vp.region.height * vp.scale
    val scrim = PhotoInk.Shade.copy(alpha = 0.55f)
    val w = br.x - tl.x
    val h = br.y - tl.y
    if (state.options.circleGuide) {
        // The circle mask: everything but the circle the avatar shows is shaded, the crop's corners too.
        val cut = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(picL, picT, picR, picB))
            addOval(Rect(tl.x, tl.y, br.x, br.y))
        }
        drawPath(cut, scrim)
        drawOval(PhotoInk.Light, Offset(tl.x, tl.y), Size(w, h), style = Stroke(width = 2.dp.toPx()))
        drawRect(PhotoInk.Light.copy(alpha = 0.35f), Offset(tl.x, tl.y), Size(w, h), style = Stroke(width = 1.dp.toPx()))
    } else {
        // Dim what is cut away: above, below, left, right of the crop, within the picture.
        drawRect(scrim, Offset(picL, picT), Size(picR - picL, tl.y - picT))
        drawRect(scrim, Offset(picL, br.y), Size(picR - picL, picB - br.y))
        drawRect(scrim, Offset(picL, tl.y), Size(tl.x - picL, br.y - tl.y))
        drawRect(scrim, Offset(br.x, tl.y), Size(picR - br.x, br.y - tl.y))
        val line = 1.dp.toPx()
        val guide = PhotoInk.Light.copy(alpha = 0.6f)
        for (i in 1..2) {
            drawLine(guide, Offset(tl.x + w * i / 3f, tl.y), Offset(tl.x + w * i / 3f, br.y), line)
            drawLine(guide, Offset(tl.x, tl.y + h * i / 3f), Offset(br.x, tl.y + h * i / 3f), line)
        }
        drawRect(PhotoInk.Light, Offset(tl.x, tl.y), Size(w, h), style = Stroke(width = 1.5.dp.toPx()))
    }
    val arm = minOf(22.dp.toPx(), w / 3f, h / 3f)
    val stroke = 4.dp.toPx()
    for ((cx, cy, sx, sy) in listOf(
        listOf(tl.x, tl.y, 1f, 1f), listOf(br.x, tl.y, -1f, 1f), listOf(tl.x, br.y, 1f, -1f), listOf(br.x, br.y, -1f, -1f),
    )) {
        drawLine(PhotoInk.Light, Offset(cx, cy), Offset(cx + arm * sx, cy), stroke)
        drawLine(PhotoInk.Light, Offset(cx, cy), Offset(cx, cy + arm * sy), stroke)
    }
}

/**
 * The canvas gestures: one finger draws (draw mode; a tap with the text tool opens the text dialog)
 * or drags the crop (crop mode, [EditGeometry.CROP_GRAB_DP] grab radius); as soon as a second finger
 * lands the gesture becomes zoom and pan for good — the stroke in progress is dropped — until every
 * finger is up.
 */
internal suspend fun PointerInputScope.editorGestures(state: ImageEditorState, density: Float, inset: Float) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        val start = viewportOf(state, w, h, inset)
        val startFrame = start.toFrame(down.position.x, down.position.y)
        var transforming = false
        var moved = 0f
        val cropStart = state.shownCrop
        val handle = if (state.mode == EditorMode.Crop) {
            cropHandleAt(startFrame, cropStart, grabRadius(density, start.scale))
        } else {
            null
        }
        if (state.mode == EditorMode.Draw && state.tool != EditTool.Text) state.strokeStart(startFrame)
        var lastCentroid: Offset? = null
        var lastSpan = 0f
        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size >= 2) {
                if (!transforming) {
                    transforming = true
                    state.strokeCancel()
                    state.cropCancel()
                }
                val c = Offset(pressed.map { it.position.x }.average().toFloat(), pressed.map { it.position.y }.average().toFloat())
                val span = pressed.map { hypot(it.position.x - c.x, it.position.y - c.y) }.average().toFloat()
                val prev = lastCentroid
                if (prev != null && lastSpan > 0f && span > 0f) {
                    val vp = viewportOf(state, w, h, inset).transformed(c.x, c.y, span / lastSpan, c.x - prev.x, c.y - prev.y)
                    state.zoom = vp.zoom
                    state.panX = vp.panX
                    state.panY = vp.panY
                }
                lastCentroid = c
                lastSpan = span
                event.changes.forEach { it.consume() }
                continue
            }
            lastCentroid = null
            if (transforming) continue
            val change = pressed.first()
            moved += abs(change.position.x - change.previousPosition.x) + abs(change.position.y - change.previousPosition.y)
            val vp = viewportOf(state, w, h, inset)
            val p = vp.toFrame(change.position.x, change.position.y)
            when (state.mode) {
                EditorMode.Draw -> if (state.tool != EditTool.Text) state.strokeTo(clampToFrame(p, state.edit.region), 1.5f / vp.scale)
                EditorMode.Crop -> if (handle != null) {
                    state.cropDrag(handle, startFrame, p, cropStart)
                } else if (state.zoom > 1f) {
                    // Off the crop on a zoomed picture: one finger (or the mouse) pans.
                    val moved1 = vp.transformed(change.position.x, change.position.y, 1f, change.position.x - change.previousPosition.x, change.position.y - change.previousPosition.y)
                    state.panX = moved1.panX
                    state.panY = moved1.panY
                }
            }
            change.consume()
        }
        if (transforming) return@awaitEachGesture
        when (state.mode) {
            EditorMode.Draw -> if (state.tool == EditTool.Text) {
                if (moved < viewConfiguration.touchSlop && startFrame in state.edit.region) state.openText(startFrame)
            } else {
                state.strokeEnd()
            }
            EditorMode.Crop -> if (handle != null) state.cropEnd()
        }
    }
}

/**
 * The mouse wheel (and a touchpad's pinch, which a browser and the desktop deliver as a wheel) zooms
 * about the pointer: one notch is ×1.15, within the viewport's 1..[EditorViewport.MAX_ZOOM].
 */
internal suspend fun PointerInputScope.wheelZoom(state: ImageEditorState, inset: Float) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            if (event.type != PointerEventType.Scroll) continue
            val change = event.changes.firstOrNull() ?: continue
            val notches = change.scrollDelta.y
            if (notches == 0f) continue
            val zoomBy = WHEEL_STEP.pow(-notches.coerceIn(-4f, 4f))
            val vp = viewportOf(state, size.width.toFloat(), size.height.toFloat(), inset).transformed(change.position.x, change.position.y, zoomBy, 0f, 0f)
            state.zoom = vp.zoom
            state.panX = vp.panX
            state.panY = vp.panY
            event.changes.forEach { it.consume() }
        }
    }
}

/** The zoom of one wheel notch. */
private const val WHEEL_STEP: Float = 1.15f

private fun clampToFrame(p: EditPoint, region: EditRect): EditPoint =
    EditPoint(p.x.coerceIn(region.x, region.right), p.y.coerceIn(region.y, region.bottom))
