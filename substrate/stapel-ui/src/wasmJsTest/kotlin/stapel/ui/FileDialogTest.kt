package stapel.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Puts the file dialogs under a pretend user gesture, misuse throwing (each browser test of a file input). */
internal fun inAGesture() {
    userActivationProbe = { ACTIVATION_ACTIVE }
    UiCanon.strict = true
    UiCanon.clear()
}

/** Ends any dialog a test left open and restores the defaults. */
internal fun restoreFileDialogs() {
    finishPendingFileDialog()
    userActivationProbe = ::browserUserActivation
    fileDialogSettleMs = FILE_DIALOG_SETTLE_MS
    UiCanon.strict = false
    UiCanon.clear()
}

/**
 * The file input's life in the page: every open ends exactly once and takes its input with it — outside a
 * gesture at once, when another dialog opens, and on a browser without the `cancel` event when the window gets
 * its focus back with no pick.
 */
class FileDialogTest {
    @BeforeTest
    fun insideAGesture() = inAGesture()

    @AfterTest
    fun restore() = restoreFileDialogs()

    @Test
    fun headlessChromeReportsNoGestureSoTheProbeSeesTheRealState() {
        assertEquals(ACTIVATION_INACTIVE, browserUserActivation(), "a test runs outside any user gesture")
    }

    @Test
    fun outsideAGestureTheInputEndsAtOnceWithNothingAndTheMisuseIsReported() {
        userActivationProbe = { ACTIVATION_INACTIVE }
        var answered = -1
        val error = assertFailsWith<IllegalArgumentException> { openFileDialog("image/*", false, "environment") { answered = dialogFileCount(it) } }
        assertTrue(error.message!!.startsWith("stapel.canon file input:"), error.message)
        assertEquals(0, answered, "the caller is answered at once, with no picture")
        assertEquals(0, dialogInputCount(), "no input is left in the page")
    }

    @Test
    fun anAppIsNotCrashedByTheMisuseAndLogsItOnce() {
        UiCanon.strict = false
        userActivationProbe = { ACTIVATION_INACTIVE }
        val answers = mutableListOf<Int>()
        repeat(2) { openFileDialog("image/*", false, "") { answers += dialogFileCount(it) } }
        assertEquals(listOf(0, 0), answers)
        assertEquals(1, UiCanon.reported.size, "one line, however often")
    }

    @Test
    fun aBrowserWithoutTheApiIsTrusted() = runTest {
        userActivationProbe = { -1 }
        val answer = CompletableDeferred<Int>()
        openFileDialog("image/*", false, "") { answer.complete(dialogFileCount(it)) }
        assertEquals(1, dialogInputCount())
        cancelDialogInput()
        assertEquals(0, answer.await())
    }

    @Test
    fun openingAnotherDialogEndsThePendingOneWithNothing() = runTest {
        val first = CompletableDeferred<Int>()
        val second = CompletableDeferred<Int>()
        openFileDialog("image/*", false, "environment") { first.complete(dialogFileCount(it)) }
        openFileDialog("image/*", true, "") { second.complete(dialogFileCount(it)) }
        assertEquals(0, first.await(), "the first dialog ended when the second opened")
        assertEquals(1, dialogInputCount(), "only the second input is in the page")
        assertFalse(second.isCompleted)
        cancelDialogInput()
        assertEquals(0, second.await())
        assertEquals(0, dialogInputCount())
    }

    @Test
    fun withoutACancelEventTheWindowsFocusComingBackEndsTheDialog() = runTest {
        fileDialogSettleMs = 30
        val answer = CompletableDeferred<Int>()
        openFileDialog("image/*", false, "environment") { answer.complete(dialogFileCount(it)) }
        focusWindow()
        assertEquals(0, answer.await(), "focus back and no change within the settle: cancelled")
        assertEquals(0, dialogInputCount())
    }

    @Test
    fun aPickThatArrivesBeforeTheSettleIsKept() = runTest {
        fileDialogSettleMs = 30
        val answer = CompletableDeferred<Int>()
        openFileDialog("image/*", false, "environment") { answer.complete(dialogFileCount(it)) }
        focusWindow()
        handDialogFileWithoutChange()
        assertEquals(1, answer.await(), "the files the input holds at the settle are the answer")
    }
}

@JsFun("(files) => files.length")
private external fun dialogFileCount(files: JsAny): Int

@JsFun("() => document.querySelectorAll('input[data-stapel-image-picker]').length")
private external fun dialogInputCount(): Int

@JsFun("() => document.querySelector('input[data-stapel-image-picker]').dispatchEvent(new Event('cancel'))")
private external fun cancelDialogInput()

@JsFun("() => window.dispatchEvent(new Event('focus'))")
private external fun focusWindow()

@JsFun(
    """() => { const t = new DataTransfer(); t.items.add(new File([new Int8Array([1])], 'a.jpg', { type: 'image/jpeg' }));
        document.querySelector('input[data-stapel-image-picker]').files = t.files; }""",
)
private external fun handDialogFileWithoutChange()
