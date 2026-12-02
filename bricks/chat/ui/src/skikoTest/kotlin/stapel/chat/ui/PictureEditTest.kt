package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadViewState
import stapel.chat.upload.LocalPicture
import stapel.chat.upload.PictureEdit
import stapel.chat.upload.PictureToSend
import stapel.chat.upload.StagePhase
import stapel.chat.upload.StagedPicture
import stapel.image.PixelSize
import stapel.image.edit.ImageEdit
import stapel.image.editor.ImageConfirmTags
import stapel.image.editor.ImageEditorTags
import stapel.ui.LocalStapelImagePicker
import stapel.ui.PickedImage
import stapel.ui.StapelImagePicker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A picker that answers [names] at once. */
private class FilesPicker(private vararg val names: String) : StapelImagePicker {
    val answered = mutableListOf<PickedImage>()
    override val available: Boolean get() = true

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit = {
        val picked = names.map { PickedImage(pickedFile(it), "file:///$it", 400, 300) }
        answered += picked
        onPicked(picked)
    }
}

private const val ROTATE_RIGHT = "stapel.image_editor.rotate.right"

/** The preview before sending and the editor on a staged picture, on the thread screen alone. */
@OptIn(ExperimentalTestApi::class)
class PictureEditTest {
    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.click(tag: String) {
        waitUntil(timeoutMillis = 5_000) { exists(tag) }
        onNode(hasTestTag(tag), useUnmergedTree = true).performSemanticsActionClick()
        waitForIdle()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performSemanticsActionClick() {
        // The click action: a synthetic tap lands on whatever the overlay draws on top, which is the point
        // of the overlay but not what these steps exercise.
        performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun ComposeUiTest.screen(state: ThreadViewState, picker: StapelImagePicker, renderer: FakeRenderer?, intents: Events<ThreadIntent>) = harness {
        CompositionLocalProvider(LocalStapelImagePicker provides picker, LocalChatImageEditRenderer provides renderer) {
            ThreadScreen(state, intents.sink, {})
        }
    }

    private fun attachable() = thread().copy(canAttach = true, composer = "the receipt")

    @Test
    fun withoutARendererAPickIsStagedAtOnceAndThumbnailsAreNotTappable() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val stored = PictureToSend(pickedFile("s.jpg"), LocalPicture("file:///s.jpg", 4, 3))
        val state = attachable().copy(staged = listOf(StagedPicture(7, "s.jpg", stored.picture, StagePhase.Done("image/s", "image"), stored)))
        screen(state, FilesPicker("p.jpg"), null, intents)
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.ATTACH)).performClick()
        waitForIdle()
        assertFalse(exists(ChatTestTags.PICTURE_CONFIRM), "no renderer: no preview")
        assertEquals("p.jpg", intents.all.filterIsInstance<ThreadIntent.Attach>().single().pictures.single().source.fileName)
        assertTrue(exists(ChatTestTags.staged(7)))
        assertFalse(exists(ChatTestTags.stagedOpen(7)), "no renderer: a staged thumbnail is not a button")
    }

    @Test
    fun onePickOpensThePreviewAndSendStagesTheUneditedPickAndSends() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val renderer = FakeRenderer()
        val picker = FilesPicker("p.jpg")
        screen(attachable(), picker, renderer, intents)
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.ATTACH)).performClick()
        waitForIdle()
        assertTrue(exists(ChatTestTags.PICTURE_CONFIRM), "one picture opens the preview")
        assertTrue(intents.all.none { it is ThreadIntent.Attach || it is ThreadIntent.AttachAndSend }, "nothing is staged before the confirm")
        click(ImageConfirmTags.PRIMARY)
        waitUntil(timeoutMillis = 5_000) { intents.all.any { it is ThreadIntent.AttachAndSend } }
        val sent = intents.all.filterIsInstance<ThreadIntent.AttachAndSend>().single().pictures.single()
        assertSame(picker.answered.single().source, sent.source, "an unedited pick goes as it was picked")
        assertNull(sent.edited)
        assertEquals("file:///p.jpg", sent.picture.preview)
        assertTrue(intents.all.none { it is ThreadIntent.ComposerChanged }, "the caption stays in the composer for the send")
        assertFalse(exists(ChatTestTags.PICTURE_CONFIRM))
    }

    @Test
    fun anEditedPickIsSentAsTheExportCarryingItsOriginalAndEdit() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val renderer = FakeRenderer()
        val picker = FilesPicker("p.jpg")
        screen(attachable(), picker, renderer, intents)
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.ATTACH)).performClick()
        click(ImageConfirmTags.CROP)
        click(ROTATE_RIGHT)
        click(ImageEditorTags.DONE)
        click(ImageConfirmTags.PRIMARY)
        waitUntil(timeoutMillis = 5_000) { intents.all.any { it is ThreadIntent.AttachAndSend } }
        val sent = intents.all.filterIsInstance<ThreadIntent.AttachAndSend>().single().pictures.single()
        assertEquals("edited-p.jpg", sent.source.fileName, "the export is what uploads")
        val edited = assertNotNull(sent.edited)
        assertSame(picker.answered.single().source, edited.original.source, "the pristine pick is kept to re-open")
        assertEquals(1, edited.edit.quarterTurns)
        assertTrue(sent.picture.preview.orEmpty().startsWith("data:image/png;base64,"), "the thumbnail draws the export: ${sent.picture.preview}")
    }

    @Test
    fun cancellingThePreviewStagesNothing() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        screen(attachable(), FilesPicker("p.jpg"), FakeRenderer(), intents)
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.ATTACH)).performClick()
        click(ImageConfirmTags.BACK)
        assertFalse(exists(ChatTestTags.PICTURE_CONFIRM))
        assertTrue(intents.all.none { it is ThreadIntent.Attach || it is ThreadIntent.AttachAndSend || it is ThreadIntent.Send }, "cancel stages nothing: ${intents.all}")
    }

    @Test
    fun severalPicksAreStagedAsThumbnailsWithoutThePreview() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        screen(attachable(), FilesPicker("a.jpg", "b.jpg"), FakeRenderer(), intents)
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.ATTACH)).performClick()
        waitForIdle()
        assertFalse(exists(ChatTestTags.PICTURE_CONFIRM))
        assertEquals(listOf("a.jpg", "b.jpg"), intents.all.filterIsInstance<ThreadIntent.Attach>().single().pictures.map { it.source.fileName })
    }

    @Test
    fun aStagedThumbnailReopensTheOriginalWithItsEditAndOnlyAChangeReplacesIt() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val renderer = FakeRenderer()
        val pristine = PictureToSend(pickedFile("p.jpg"), LocalPicture("file:///p.jpg", 400, 300))
        val stored = ImageEdit(PixelSize(400, 300), quarterTurns = 1)
        val staged = PictureToSend(pickedFile("edited-p.jpg"), LocalPicture("file:///e.jpg", 300, 400), PictureEdit(pristine, stored))
        val state = attachable().copy(staged = listOf(StagedPicture(7, "edited-p.jpg", staged.picture, StagePhase.Done("image/e", "image"), staged)))
        screen(state, FilesPicker(), renderer, intents)
        waitForIdle()

        click(ChatTestTags.stagedOpen(7))
        assertTrue(exists(ChatTestTags.PICTURE_CONFIRM))
        click(ImageConfirmTags.PRIMARY)
        waitUntil(timeoutMillis = 5_000) { !exists(ChatTestTags.PICTURE_CONFIRM) }
        assertEquals(listOf("p.jpg"), renderer.decoded, "the preview decodes the pristine pick, never the export")
        assertEquals("p.jpg" to stored, renderer.rendered.single(), "it starts from the stored edit")
        waitForIdle()
        assertTrue(intents.all.none { it is ThreadIntent.ReplaceUpload }, "an unchanged confirm does not upload again")

        click(ChatTestTags.stagedOpen(7))
        click(ImageConfirmTags.CROP)
        click(ROTATE_RIGHT)
        click(ImageEditorTags.DONE)
        click(ImageConfirmTags.PRIMARY)
        waitUntil(timeoutMillis = 5_000) { intents.all.any { it is ThreadIntent.ReplaceUpload } }
        val replace = intents.all.filterIsInstance<ThreadIntent.ReplaceUpload>().single()
        assertEquals(7L, replace.id)
        assertEquals(2, assertNotNull(replace.picture.edited).edit.quarterTurns, "the new turn lands on the stored one")
        assertSame(pristine, replace.picture.pristine, "still edited from the pristine pick")
        assertEquals("edited-p.jpg", replace.picture.source.fileName)
        assertEquals("p.jpg", renderer.rendered.last().first, "the export is made from the pristine pick")
    }
}
