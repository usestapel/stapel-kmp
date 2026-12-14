package stapel.showcase.stories.image.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.io.Buffer
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.KeepReason
import stapel.image.PixelSize
import stapel.image.PreparedImage
import stapel.image.edit.EditGeometry
import stapel.image.edit.EditPoint
import stapel.image.edit.EditRect
import stapel.image.edit.EditShape
import stapel.image.edit.EditThickness
import stapel.image.edit.EditTool
import stapel.image.edit.ImageEdit
import stapel.image.edit.ImageEditRenderer
import stapel.image.edit.WorkingCopy
import stapel.image.editor.EditablePicture
import stapel.image.editor.EditorMode
import stapel.image.editor.ImageConfirmOverlay
import stapel.image.editor.ImageEditor
import stapel.image.editor.ImageEditorBundle
import stapel.image.editor.ImageEditorOptions
import stapel.image.editor.ImageEditorState
import stapel.showcase.CanvasOptions
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState

/** The story picture's full upright size (what an edit's coordinates are in). */
private val DISPLAY = PixelSize(2400, 1800)

/**
 * A synthetic landscape, drawn once into a 1200 × 900 bitmap (the working copy of a 2400 × 1800
 * "photo"): sky, sun, hills, a house. Deterministic: no decoding, no loading.
 */
private val storyBitmap: ImageBitmap by lazy {
    val bitmap = ImageBitmap(1200, 900)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(1200f, 900f)) {
        drawRect(Brush.verticalGradient(listOf(Color(0xFF3B82C4), Color(0xFFBFE0F5)), endY = 620f), size = Size(1200f, 620f))
        drawCircle(Color(0xFFFFD166), radius = 70f, center = Offset(930f, 170f))
        val far = Path().apply {
            moveTo(0f, 560f); quadraticTo(300f, 400f, 620f, 540f); quadraticTo(900f, 650f, 1200f, 480f); lineTo(1200f, 900f); lineTo(0f, 900f); close()
        }
        drawPath(far, Color(0xFF5E9E5A))
        val near = Path().apply {
            moveTo(0f, 720f); quadraticTo(420f, 600f, 820f, 720f); quadraticTo(1020f, 780f, 1200f, 700f); lineTo(1200f, 900f); lineTo(0f, 900f); close()
        }
        drawPath(near, Color(0xFF3F7D3C))
        drawRect(Color(0xFFF4EBDD), Offset(250f, 520f), Size(220f, 160f))
        drawPath(Path().apply { moveTo(230f, 525f); lineTo(360f, 420f); lineTo(490f, 525f); close() }, Color(0xFFB5523B))
        drawRect(Color(0xFF6B4F3A), Offset(340f, 600f), Size(46f, 80f))
        drawRect(Color(0xFF8CC7E8), Offset(280f, 560f), Size(40f, 36f))
        drawRect(Color(0xFF8CC7E8), Offset(405f, 560f), Size(40f, 36f))
    }
    bitmap
}

private fun storyPicture(): EditablePicture =
    EditablePicture(ImageSource("landscape.jpg", "image/jpeg", 0L) { Buffer() }, storyBitmap, DISPLAY)

/** A renderer that is never asked in a story (the primary action is not pressed while recording). */
private object StoryRenderer : ImageEditRenderer {
    override suspend fun workingCopy(source: ImageSource, maxLongEdge: Int): WorkingCopy? = null

    override suspend fun render(source: ImageSource, edit: ImageEdit, policy: DownscalePolicy): PreparedImage =
        PreparedImage.kept(source, KeepReason.Unedited)
}

private val red = EditGeometry.PALETTE[0]
private val orange = EditGeometry.PALETTE[1]
private val blue = EditGeometry.PALETTE[3]
private val white = EditGeometry.PALETTE[4]

/** Marks in frame pixels of the 2400 × 1800 picture (bold and medium widths for its scale factor 2.4). */
private val marks: List<EditShape> = listOf(
    EditShape.Arrow(red, 24f, EditPoint(1500f, 520f), EditPoint(960f, 980f)),
    EditShape.Rect(orange, 24f, EditRect(440f, 800f, 560f, 600f)),
    EditShape.Pencil(
        white, 24f,
        listOf(EditPoint(1700f, 250f), EditPoint(1780f, 190f), EditPoint(1900f, 170f), EditPoint(2010f, 200f), EditPoint(2060f, 290f), EditPoint(2020f, 400f)),
    ),
    EditShape.Line(blue, 14f, EditPoint(150f, 1500f), EditPoint(1150f, 1500f)),
)

private val labels: List<EditShape> = listOf(
    EditShape.Text(white, 91f, EditPoint(1420f, 380f), "Our house"),
    EditShape.Text(EditGeometry.PALETTE[5], 62f, EditPoint(160f, 1530f), "Path to the lake\nabout 2 km"),
)

private val storyStates = listOf(
    StoryState("default", "English"),
    StoryState("ru", "Russian", locale = "ru"),
    StoryState("rtl", "Right to left", rtl = true, locale = "ar"),
)

private val canvas = CanvasOptions(padding = 0.dp, height = 720.dp)

@Composable
private fun StoryScope.Editor(make: () -> ImageEditorState) {
    val state = remember(this.state.id) { make() }
    ImageEditor(storyPicture().bitmap, state, onCancel = { event("cancel") }, onDone = { event("done") })
}

private val drawStory = Story(
    "draw", "Draw", "Image editor", StoryKind.Composite,
    description = "Draw mode: an arrow, a rectangle, a pencil stroke and a line over the picture; the pencil tool, red, medium. " +
        "Undo is available, redo is not.",
    states = storyStates,
    canvas = canvas,
    snippet = "val state = rememberImageEditorState(picture.display, previousEdit)\n" +
        "ImageEditor(picture.bitmap, state, onCancel = ::close, onDone = { edit -> save(edit) })",
) {
    Editor {
        ImageEditorState(DISPLAY, ImageEdit(DISPLAY)).also { s -> s.apply(s.edit.copy(shapes = marks)) }
    }
}

private val textStory = Story(
    "text", "Text", "Image editor", StoryKind.Composite,
    description = "Labels: outlined so they read on any picture, multi-line, sized by the thickness. " +
        "The text tool is selected; the second state shows the text dialog (the skin's dialog and text field).",
    states = listOf(
        StoryState("default", "Labels"),
        StoryState("dialog", "Text dialog"),
        StoryState("ru", "Russian", locale = "ru"),
    ),
    canvas = canvas,
) {
    val dialog = state.id == "dialog"
    Editor {
        ImageEditorState(DISPLAY, ImageEdit(DISPLAY)).also { s ->
            s.apply(s.edit.copy(shapes = marks.take(2) + labels))
            s.tool = EditTool.Text
            s.color = white
            s.thickness = EditThickness.Bold
            if (dialog) s.openText(EditPoint(1200f, 700f))
        }
    }
}

private val cropStory = Story(
    "crop", "Crop", "Image editor", StoryKind.Composite,
    description = "Crop mode: the whole frame with the crop over it — the outside dimmed, thirds lines, corner handles — " +
        "and the warning that some marks fall outside the crop. Turn, flip and back-to-draw below.",
    states = listOf(
        StoryState("default", "Cropped, marks outside"),
        StoryState("turned", "Turned right and flipped"),
        StoryState("ru", "Russian", locale = "ru"),
    ),
    canvas = canvas,
) {
    val turned = state.id == "turned"
    Editor {
        ImageEditorState(DISPLAY, ImageEdit(DISPLAY), ImageEditorOptions(initialMode = EditorMode.Crop)).also { s ->
            s.apply(s.edit.copy(shapes = marks, crop = EditRect(600f, 300f, 1500f, 1200f)))
            if (turned) {
                s.rotateRight()
                s.flipHorizontal()
            }
        }
    }
}

private val avatarStory = Story(
    "avatar", "Avatar crop", "Image editor", StoryKind.Composite,
    description = "ImageEditorOptions.Avatar: opens in crop mode with the largest centred square under a circle mask " +
        "(everything the round avatar will not show is shaded, the square's corners too); no drawing tools. The wheel " +
        "(or a pinch) zooms about the pointer, a drag off the crop pans the zoomed picture. Exported at most 512 × 512 " +
        "(DownscalePolicy.Avatar).",
    states = listOf(
        StoryState("default", "Square under a circle mask"),
        StoryState("face", "A smaller crop on the house"),
        StoryState("ru", "Russian", locale = "ru"),
    ),
    canvas = canvas,
    snippet = "ImageConfirmOverlay(picture, renderer, primaryLabel = \"Set as avatar\", onConfirm = { upload(it.image) }, " +
        "onCancel = ::close, options = ImageEditorOptions.Avatar, policy = DownscalePolicy.Avatar, openEditor = EditorMode.Crop)",
) {
    val face = state.id == "face"
    Editor {
        ImageEditorState(DISPLAY, ImageEditorOptions.Avatar.startEdit(DISPLAY), ImageEditorOptions.Avatar).also { s ->
            if (face) s.apply(s.edit.copy(crop = EditRect(400f, 750f, 900f, 900f)))
        }
    }
}

private val confirmStory = Story(
    "confirm", "Confirm overlay", "Image editor", StoryKind.Composite,
    description = "ImageConfirmOverlay before sending: the picture with its edit (cropped, marked), back, crop and draw " +
        "buttons, cancel and the primary action. Crop or draw opens the editor on the pristine source with the edit applied.",
    states = storyStates,
    canvas = canvas,
    snippet = "ImageConfirmOverlay(picture, renderer, primaryLabel = \"Send\", onConfirm = { queue.add(it.image) }, onCancel = ::close)",
) {
    val edit = remember { ImageEdit(DISPLAY, shapes = marks + labels.take(1), crop = EditRect(300f, 150f, 1900f, 1500f)) }
    ImageConfirmOverlay(
        storyPicture(), StoryRenderer, primaryLabel = if (state.locale == "ru") "Отправить" else "Send",
        onConfirm = { event("confirm") }, onCancel = { event("cancel") }, initialEdit = edit,
    )
}

/** The image editor's stories. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "image-editor",
    title = "Image editor",
    stories = listOf(drawStory, textStory, cropStory, avatarStory, confirmStory),
    environment = StoryEnvironment(bundles = listOf(ImageEditorBundle), locales = listOf("en", "ru")),
)
