package stapel.chat.ui.demo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import kotlinx.io.Buffer
import stapel.chat.ui.ChatPictureConfirmState
import stapel.chat.ui.LocalChatImageEditRenderer
import stapel.chat.ui.ThreadScreen
import stapel.chat.upload.LocalPicture
import stapel.chat.upload.PictureEdit
import stapel.chat.upload.PictureToSend
import stapel.chat.upload.StagePhase
import stapel.chat.upload.StagedPicture
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.KeepReason
import stapel.image.PixelSize
import stapel.image.PreparedImage
import stapel.image.edit.EditGeometry
import stapel.image.edit.EditPoint
import stapel.image.edit.EditRect
import stapel.image.edit.EditShape
import stapel.image.edit.ImageEdit
import stapel.image.edit.ImageEditRenderer
import stapel.image.edit.WorkingCopy
import stapel.image.editor.EditablePicture
import stapel.image.editor.EditorMode
import stapel.showcase.Story
import stapel.showcase.StoryKind
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget

/** Stories decode nothing and export nothing: the pictures are drawn in code and handed over decoded. */
private object StoryRenderer : ImageEditRenderer {
    override suspend fun workingCopy(source: ImageSource, maxLongEdge: Int): WorkingCopy? = null

    override suspend fun render(source: ImageSource, edit: ImageEdit, policy: DownscalePolicy): PreparedImage = PreparedImage.kept(source, KeepReason.Unedited)
}

/** The full-resolution size the story picture stands for (its working copy is 1 / 4 of it). */
private val PHOTO = PixelSize(1600, 1200)

private fun file(name: String): ImageSource = ImageSource(name, "image/jpeg", 0) { Buffer() }

/** A landscape photo of a receipt on a table, drawn in code (deterministic pixels, no decoding). */
private fun photo(): ImageBitmap {
    val bitmap = ImageBitmap(400, 300)
    val canvas = Canvas(bitmap)
    fun fill(color: Long, rect: Rect) = canvas.drawRect(rect, Paint().apply { this.color = Color(color) })
    fill(0xFF8D6E63, Rect(0f, 0f, 400f, 300f))
    fill(0xFF795548, Rect(0f, 220f, 400f, 300f))
    fill(0xFFFAFAF5, Rect(120f, 40f, 280f, 270f))
    for (i in 0 until 8) fill(0xFF9E9E9E, Rect(140f, 70f + i * 22f, if (i % 3 == 2) 220f else 260f, 78f + i * 22f))
    fill(0xFF424242, Rect(140f, 248f, 260f, 256f))
    canvas.drawCircle(Offset(340f, 70f), 34f, Paint().apply { color = Color(0xFF4FC3F7) })
    return bitmap
}

private fun pristine(n: Int): PictureToSend = PictureToSend(file("IMG_$n.jpg"), S.local(n, PHOTO.width, PHOTO.height))

/** The marks of a staged picture edited earlier: an arrow at the total and a box round it. */
private val storedEdit = ImageEdit(
    PHOTO,
    shapes = listOf(
        EditShape.Arrow(EditGeometry.PALETTE[0], 24f, EditPoint(280f, 1150f), EditPoint(520f, 1000f)),
        EditShape.Rect(EditGeometry.PALETTE[0], 24f, EditRect(540f, 950f, 520f, 120f)),
    ),
)

private val S = ChatSamples

@Composable
private fun WithEditor(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalChatImageEditRenderer provides StoryRenderer) { LocalPictures(content) }
}

private fun picture(id: String, title: String, states: List<StoryState> = emptyList(), content: @Composable stapel.showcase.StoryScope.() -> Unit): Story =
    Story(id, title, "Thread", StoryKind.Screen, states = states, covers = setOf(StoryTarget.Screen("Thread")), content = content)

/** The preview before a picture is sent and the editor on a staged one. */
internal val pictureStories: List<Story> = listOf(
    picture("thread.picture_confirm", "Thread, one picture picked: the preview before sending", listOf(StoryState.Default, StoryState("ru", "Russian", locale = "ru"))) {
        val confirm = remember {
            ChatPictureConfirmState().apply { openPicked(pristine(1), EditablePicture(file("IMG_1.jpg"), photo(), PHOTO)) }
        }
        WithEditor {
            ThreadScreen(S.thread().copy(canAttach = true, composer = "Here is the receipt"), { event(it.toString()) }, { event("back") }, pictureConfirm = confirm)
        }
    },
    picture("thread.picture_reedit", "Thread, a staged picture re-opened in the editor with its marks") {
        val edited = PictureToSend(file("IMG_2-edited.jpg"), S.local(2), PictureEdit(pristine(2), storedEdit))
        val staged = listOf(
            StagedPicture(1, "IMG_1.jpg", S.local(1), StagePhase.Done("image/a", "image"), pristine(1)),
            StagedPicture(2, "IMG_2-edited.jpg", edited.picture, StagePhase.Done("image/b", "image"), edited),
        )
        val confirm = remember {
            ChatPictureConfirmState().apply { openStaged(staged[1], EditablePicture(file("IMG_2.jpg"), photo(), PHOTO), EditorMode.Draw) }
        }
        WithEditor {
            ThreadScreen(S.thread().copy(canAttach = true, staged = staged), { event(it.toString()) }, { event("back") }, pictureConfirm = confirm)
        }
    },
)
