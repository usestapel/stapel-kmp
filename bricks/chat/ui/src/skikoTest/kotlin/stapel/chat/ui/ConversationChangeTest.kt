package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CompletableDeferred
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadViewState
import stapel.ui.LocalStapelImagePicker
import stapel.ui.PickedImage
import stapel.ui.StapelImagePicker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A picker whose answer comes when the test gives it. */
private class SlowPicker : StapelImagePicker {
    var answer: (List<PickedImage>) -> Unit = {}
    override val available: Boolean get() = true

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit = { answer = onPicked }
}

/** One thread screen that is given another conversation without being made anew. */
@OptIn(ExperimentalTestApi::class)
class ConversationChangeTest {
    private class Shown(val recorder: FakeRecorder, val picker: SlowPicker) {
        var conversation by mutableStateOf("c1")

        /** What each conversation was told, as its own presenter would be. */
        val told = mapOf("c1" to Events<ThreadIntent>(), "c2" to Events<ThreadIntent>())
        val hoisted = ChatPictureConfirmState()
    }

    private fun state(id: String): ThreadViewState = thread().let { s ->
        s.copy(thread = s.thread.copy(conversationId = id, conversation = conversation(id)), canRecord = true, canAttach = true)
    }

    private fun ComposeUiTest.screen(hoist: Boolean = false): Shown {
        val shown = Shown(FakeRecorder(), SlowPicker())
        harness {
            CompositionLocalProvider(
                LocalChatAudio provides ChatAudio(recorder = shown.recorder),
                LocalStapelImagePicker provides shown.picker,
                LocalChatImageEditRenderer provides FakeRenderer(),
            ) {
                val sink = shown.told.getValue(shown.conversation).sink
                if (hoist) {
                    ThreadScreen(state(shown.conversation), sink, {}, pictureConfirm = shown.hoisted)
                } else {
                    ThreadScreen(state(shown.conversation), sink, {})
                }
            }
        }
        waitForIdle()
        return shown
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.mic(act: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) {
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput(act)
        waitForIdle()
    }

    private fun Shown.sent(id: String) = told.getValue(id).all.filter { it is ThreadIntent.SendVoice || it is ThreadIntent.StageVoice || it is ThreadIntent.Attach || it is ThreadIntent.AttachAndSend }

    @Test
    fun aRecordingUnderWayIsDiscardedAndGoesToNobody() = runComposeUiTest {
        val s = screen()
        mic { down(center) }
        assertTrue(exists(ChatTestTags.RECORDING))
        s.conversation = "c2"
        waitForIdle()
        assertFalse(exists(ChatTestTags.RECORDING), "the other person's composer does not record")
        assertEquals(1, s.recorder.last.cancels)
        mic { up() }
        assertEquals(emptyList(), s.sent("c1") + s.sent("c2"))
        mic { down(center) }
        assertEquals(2, s.recorder.recordings.size, "the next press records here")
        mic { up() }
        assertEquals(1, s.sent("c2").size)
        assertEquals(emptyList(), s.sent("c1"))
    }

    @Test
    fun anOpenPicturePreviewClosesWithItsConversation() = runComposeUiTest {
        val s = screen()
        onAllNodes(hasTestTag(ChatTestTags.ATTACH), useUnmergedTree = true)[0].performTouchInput { down(center); up() }
        waitForIdle()
        s.picker.answer(listOf(PickedImage(pickedFile("a.jpg"), "file:///a.jpg", 400, 300)))
        waitForIdle()
        assertTrue(exists(ChatTestTags.PICTURE_CONFIRM))
        s.conversation = "c2"
        waitForIdle()
        assertFalse(exists(ChatTestTags.PICTURE_CONFIRM))
        s.conversation = "c1"
        waitForIdle()
        assertFalse(exists(ChatTestTags.PICTURE_CONFIRM), "coming back")
        assertEquals(emptyList(), s.sent("c1") + s.sent("c2"))
    }

    @Test
    fun aHoistedPreviewClosesToo() = runComposeUiTest {
        val s = screen(hoist = true)
        s.hoisted.openPicked(PickedImage(pickedFile("a.jpg"), "file:///a.jpg", 400, 300).toPictureToSend())
        waitForIdle()
        assertTrue(exists(ChatTestTags.PICTURE_CONFIRM))
        s.conversation = "c2"
        waitForIdle()
        assertFalse(s.hoisted.isOpen)
        assertFalse(exists(ChatTestTags.PICTURE_CONFIRM))
    }

    @Test
    fun aPictureThatIsPickedAfterTheChangeIsNotStagedForTheOtherPerson() = runComposeUiTest {
        val s = screen(hoist = true)
        onAllNodes(hasTestTag(ChatTestTags.ATTACH), useUnmergedTree = true)[0].performTouchInput { down(center); up() }
        waitForIdle()
        s.conversation = "c2"
        waitForIdle()
        s.picker.answer(listOf(PickedImage(pickedFile("a.jpg"), "file:///a.jpg", 400, 300)))
        waitForIdle()
        assertFalse(exists(ChatTestTags.PICTURE_CONFIRM))
        assertEquals(emptyList(), s.sent("c1") + s.sent("c2"))
    }

    @Test
    fun aMicrophoneStillOpeningWhenTheConversationChangesDoesNotStayOn() = runComposeUiTest {
        val s = screen()
        val opened = CompletableDeferred<Unit>()
        s.recorder.opening = opened
        mic { down(center) }
        assertEquals(0, s.recorder.recordings.size)
        s.conversation = "c2"
        waitForIdle()
        opened.complete(Unit)
        waitForIdle()
        assertEquals(1, s.recorder.last.cancels, "nobody is there to end it")
        assertFalse(exists(ChatTestTags.RECORDING))
        mic { up() }
        assertEquals(emptyList(), s.sent("c1") + s.sent("c2"))
        s.recorder.opening = null
        mic { down(center) }
        assertTrue(exists(ChatTestTags.RECORDING), "the next press records")
        mic { up() }
        assertEquals(1, s.sent("c2").size)
    }

    @Test
    fun severalPicturesPickedAfterTheChangeAreStagedForNobody() = runComposeUiTest {
        val s = screen()
        onAllNodes(hasTestTag(ChatTestTags.ATTACH), useUnmergedTree = true)[0].performTouchInput { down(center); up() }
        waitForIdle()
        s.conversation = "c2"
        waitForIdle()
        s.picker.answer(listOf("a.jpg", "b.jpg").map { PickedImage(pickedFile(it), "file:///$it", 400, 300) })
        waitForIdle()
        assertEquals(emptyList(), s.sent("c1") + s.sent("c2"))
    }
}
