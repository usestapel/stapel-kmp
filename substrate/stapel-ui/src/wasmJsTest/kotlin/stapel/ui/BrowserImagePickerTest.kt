package stapel.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.io.readByteArray
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The browser picker on synthetic `File`s, through the seam. The native file dialog cannot be driven
 * headless: the launcher's `<input type="file">` is found in the page and handed files through a
 * `DataTransfer`, then its `change` / `cancel` event is dispatched, which is what the dialog does. Drops and
 * pastes are real `DragEvent` / `ClipboardEvent`s carrying files.
 */
class BrowserImagePickerTest {
    @BeforeTest
    fun insideAGesture() = inAGesture()

    @AfterTest
    fun restore() = restoreFileDialogs()

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)

    @Test
    fun theLauncherOpensAFileInputAndAnswersThePickedPictures() = runTest {
        val picker = BrowserImagePicker()
        val picked = CompletableDeferred<List<PickedImage>>()
        picker.open(max = 2, scope = this) { picked.complete(it) }
        assertEquals("image/*|true", inputState())
        handInput(files(file(png, "a.png", "image/png"), file(byteArrayOf(9, 9), "b.jpg", "image/jpeg"), file(byteArrayOf(7), "c.png", "image/png")))
        val pictures = picked.await()
        assertEquals(listOf("a.png", "b.jpg"), pictures.map { it.source.fileName }, "at most max, in order")
        assertEquals("image/png", pictures[0].source.contentType)
        assertEquals(png.size.toLong(), pictures[0].source.size)
        assertContentEquals(png, pictures[0].source.open().let { kotlinx.io.Buffer().apply { it.readAtMostTo(this, 1 shl 20) } }.readByteArray())
        assertTrue(pictures[0].preview!!.startsWith("blob:"), "a blob URL the loader draws")
        assertEquals(0, inputCount(), "the input leaves the page")
    }

    @Test
    fun oneAskedPictureIsNotMultipleAndACancelAnswersNothing() = runTest {
        val picked = CompletableDeferred<List<PickedImage>>()
        BrowserImagePicker().open(max = 1, scope = this) { picked.complete(it) }
        assertEquals("image/*|false", inputState())
        cancelInput()
        assertEquals(emptyList(), picked.await())
        assertEquals(0, inputCount())
    }

    @Test
    fun aPastedPictureArrivesAndTheTextPasteIsLeftAlone() = runTest {
        val picker = BrowserImagePicker()
        val arrival = async(start = CoroutineStart.UNDISPATCHED) { picker.arrivals.first() }
        yield()
        val text = dispatchPaste(files(file("hello".encodeToByteArray(), "note.txt", "text/plain")))
        assertFalse(text, "a paste without pictures keeps its default")
        assertTrue(dispatchPaste(files(file(png, "shot.png", "image/png"), file("x".encodeToByteArray(), "x.txt", "text/plain"))))
        val arrived = arrival.await()
        assertEquals(ImageArrival.Pasted, arrived.via)
        assertEquals(listOf("shot.png"), arrived.pictures.map { it.source.fileName })
    }

    @Test
    fun aDroppedPictureArrivesWhileCollectedAndNotAfter() = runTest {
        val picker = BrowserImagePicker()
        val arrival = async(start = CoroutineStart.UNDISPATCHED) { picker.arrivals.first() }
        yield()
        assertTrue(dispatchDrag("dragover", files(file(png, "p.png", "image/png"))), "dragover is taken so the drop is allowed")
        assertTrue(dispatchDrag("drop", files(file(png, "p.png", "image/png"))))
        val arrived = arrival.await()
        assertEquals(ImageArrival.Dropped, arrived.via)
        assertContentEquals(png, arrived.pictures.single().source.open().let { kotlinx.io.Buffer().apply { it.readAtMostTo(this, 1 shl 20) } }.readByteArray())
        yield()
        assertFalse(dispatchDrag("drop", files(file(png, "p.png", "image/png"))), "nobody collects: the page keeps the drop")
        assertFalse(dispatchPaste(files(file(png, "p.png", "image/png"))))
    }

    @Test
    fun theAcceptListFiltersDropsByTypeAndSuffix() = runTest {
        val picker = BrowserImagePicker(accept = "image/png, .heic")
        val arrival = async(start = CoroutineStart.UNDISPATCHED) { picker.arrivals.first() }
        yield()
        dispatchDrag(
            "drop",
            files(file(byteArrayOf(1), "a.jpg", "image/jpeg"), file(byteArrayOf(2), "b.HEIC", ""), file(png, "c.png", "image/png")),
        )
        assertEquals(listOf("b.HEIC", "c.png"), arrival.await().pictures.map { it.source.fileName })
        assertEquals(null, arrival.await().pictures[0].source.contentType, "an unknown type stays unknown")
    }

    private fun handInput(files: JsAny) = setInputFiles(files)
}

private fun file(bytes: ByteArray, name: String, type: String): JsAny {
    val array = newInt8Array(bytes.size)
    bytes.forEachIndexed { i, b -> setByte(array, i, b) }
    return newFile(array, name, type)
}

private fun files(vararg f: JsAny): JsAny {
    val list = newArray()
    f.forEach { push(list, it) }
    return transfer(list)
}

@JsFun("(n) => new Int8Array(n)")
private external fun newInt8Array(size: Int): JsAny

@JsFun("(a, i, b) => { a[i] = b; }")
private external fun setByte(array: JsAny, index: Int, value: Byte)

@JsFun("(bytes, name, type) => new File([bytes], name, { type: type })")
private external fun newFile(bytes: JsAny, name: String, type: String): JsAny

@JsFun("() => []")
private external fun newArray(): JsAny

@JsFun("(a, x) => { a.push(x); }")
private external fun push(array: JsAny, item: JsAny)

@JsFun("(list) => { const t = new DataTransfer(); list.forEach((f) => t.items.add(f)); return t; }")
private external fun transfer(list: JsAny): JsAny

@JsFun("() => { const i = document.querySelector('input[data-stapel-image-picker]'); return i.accept + '|' + i.multiple; }")
private external fun inputState(): String

@JsFun("() => document.querySelectorAll('input[data-stapel-image-picker]').length")
private external fun inputCount(): Int

@JsFun(
    """(t) => { const i = document.querySelector('input[data-stapel-image-picker]'); i.files = t.files;
        i.dispatchEvent(new Event('change')); }""",
)
private external fun setInputFiles(transfer: JsAny)

@JsFun("() => document.querySelector('input[data-stapel-image-picker]').dispatchEvent(new Event('cancel'))")
private external fun cancelInput()

/** Dispatches a paste carrying [transfer]; true when the page's default was prevented (the picker took it). */
@JsFun(
    """(t) => { const e = new ClipboardEvent('paste', { clipboardData: t, bubbles: true, cancelable: true });
        document.body.dispatchEvent(e); return e.defaultPrevented; }""",
)
private external fun dispatchPaste(transfer: JsAny): Boolean

@JsFun(
    """(type, t) => { const e = new DragEvent(type, { dataTransfer: t, bubbles: true, cancelable: true });
        document.body.dispatchEvent(e); return e.defaultPrevented; }""",
)
private external fun dispatchDrag(type: String, transfer: JsAny): Boolean
