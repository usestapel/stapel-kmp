package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.await
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.io.Buffer
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import stapel.image.ImageSource
import kotlin.js.Promise

/**
 * The browser's picture picker behind [StapelImagePicker]: what an app provides as [LocalStapelImagePicker]
 * in its web build.
 *
 * - The launcher opens the browser's file dialog (`<input type="file">` with [accept], `multiple` when more
 *   than one picture is asked for). No permission is involved; a cancelled dialog answers an empty list (the
 *   input's `cancel` event, or the window's focus coming back with no pick where there is no such event; see
 *   [openFileDialog]). `capture` is not set: on a phone it would
 *   replace the photo library by the camera; the camera is `BrowserCamera` behind [StapelCamera].
 * - [arrivals]: while collected, files dropped on the page and pasted into it that match [accept] arrive as
 *   [ArrivedImages] (the drop and the paste are taken from the page only when they carry such files; text
 *   pastes and other drops keep their behaviour).
 * - Each picture's bytes are read once when it is picked (a `File` is read asynchronously, the seam's
 *   `ImageSource.open` is synchronous) and its [PickedImage.preview] is a `blob:` URL of the file
 *   (`stapel-image-compose`'s loader draws it). The URL lives as long as the page.
 *
 * @param accept the input's `accept` list: MIME types, wildcards such as `image/` + `*`, or `.ext` suffixes.
 */
public class BrowserImagePicker(private val accept: String = "image/*") : StapelImagePicker {
    override val available: Boolean get() = true

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit {
        val latest by rememberUpdatedState(onPicked)
        val scope = rememberCoroutineScope()
        return remember(max, scope) { { open(max, scope) { latest(it) } } }
    }

    /** Opens the file dialog for at most [max] pictures; [onPicked] runs in [scope] once they are read. */
    internal fun open(max: Int, scope: CoroutineScope, onPicked: (List<PickedImage>) -> Unit) {
        openFileDialog(accept, max > 1, "") { files -> scope.launch { onPicked(readPicked(files).take(max)) } }
    }

    override val arrivals: Flow<ArrivedImages> = callbackFlow {
        val remover = listenForPictures(accept) { files, pasted ->
            launch {
                val pictures = readPicked(files)
                if (pictures.isNotEmpty()) send(ArrivedImages(pictures, if (pasted) ImageArrival.Pasted else ImageArrival.Dropped))
            }
        }
        awaitClose { removeListeners(remover) }
    }
}

/** Reads every `File` of the JS array [files] into a [PickedImage]. */
internal suspend fun readPicked(files: JsAny): List<PickedImage> = (0 until fileCount(files)).map { i ->
    val file = fileAt(files, i)
    val bytes = fileBytes(file).await<Int8Array>().toByteArray()
    val name = fileName(file).ifEmpty { "picture" }
    PickedImage(
        source = ImageSource(name, fileType(file).ifEmpty { null }, bytes.size.toLong()) { Buffer().apply { write(bytes) } },
        preview = objectUrl(file),
    )
}

/** The `accept` rule of an `<input type="file">`, applied to a dropped or pasted file. */
private const val ACCEPTS = """(accept, f) => accept.split(',').map((a) => a.trim().toLowerCase()).filter((a) => a).some((a) =>
    a.startsWith('.') ? f.name.toLowerCase().endsWith(a)
        : a.endsWith('/*') ? (f.type || '').toLowerCase().startsWith(a.slice(0, -1))
        : (f.type || '').toLowerCase() === a)"""

/**
 * Opens the browser's file dialog — or, with `capture` (`environment` / `user`) on a phone, its camera — through a
 * hidden `<input type="file">` clicked at once: called synchronously from a tap, the click is inside the person's
 * gesture, which iOS Safari requires. `onFiles` gets the chosen files, or an empty array when the dialog ended
 * without a pick. It is called exactly once, and the input leaves the page with it:
 *
 * - outside a user gesture (`navigator.userActivation.isActive` false where the browser has it) the browser
 *   would ignore the click and no event would ever come: it ends at once, and the misuse is reported
 *   ([UiCanon]: a test fails, an app logs one `stapel.canon` line);
 * - opening another dialog ends the pending one (one input at a time in the page);
 * - a browser without the input's `cancel` event (iOS before 16.4, some in-app webviews) is covered by the
 *   window getting its focus back: when no `change` arrived [FILE_DIALOG_SETTLE_MS] after it, the dialog ended.
 */
internal fun openFileDialog(accept: String, multiple: Boolean, capture: String, onFiles: (JsAny) -> Unit) {
    if (userActivationProbe() == ACTIVATION_INACTIVE) {
        finishPendingFileDialog()
        onFiles(noFiles())
        UiCanon.report(
            "file input",
            "opened outside a user gesture: the browser ignores the click (call the launcher synchronously from a click)",
        )
        return
    }
    openFileInput(accept, multiple, capture, fileDialogSettleMs, onFiles)
}

/** How long after the window regains focus a dialog with no `change` counts as cancelled. */
internal const val FILE_DIALOG_SETTLE_MS: Int = 1000

/** [FILE_DIALOG_SETTLE_MS]; a test shortens it. */
internal var fileDialogSettleMs: Int = FILE_DIALOG_SETTLE_MS

/** `navigator.userActivation.isActive`: [ACTIVATION_ACTIVE], [ACTIVATION_INACTIVE] or -1 where the browser has no such API. */
internal var userActivationProbe: () -> Int = ::browserUserActivation

internal const val ACTIVATION_ACTIVE: Int = 1
internal const val ACTIVATION_INACTIVE: Int = 0

@JsFun("() => { const a = navigator.userActivation; return a && typeof a.isActive === 'boolean' ? (a.isActive ? 1 : 0) : -1; }")
internal external fun browserUserActivation(): Int

@JsFun("() => []")
private external fun noFiles(): JsAny

@JsFun("() => { const p = globalThis.__stapelFileDialog; if (p) p([]); }")
internal external fun finishPendingFileDialog()

@JsFun(
    """(accept, multiple, capture, settleMs, onFiles) => {
        const previous = globalThis.__stapelFileDialog;
        if (previous) previous([]);
        const input = document.createElement('input');
        input.type = 'file';
        input.accept = accept;
        input.multiple = multiple;
        if (capture) input.setAttribute('capture', capture);
        input.setAttribute('data-stapel-image-picker', '');
        input.style.display = 'none';
        document.body.appendChild(input);
        let done = false;
        let settle;
        const onFocus = () => {
            clearTimeout(settle);
            settle = setTimeout(() => finish(Array.from(input.files || [])), settleMs);
        };
        const finish = (files) => {
            if (done) return;
            done = true;
            clearTimeout(settle);
            window.removeEventListener('focus', onFocus);
            if (globalThis.__stapelFileDialog === finish) globalThis.__stapelFileDialog = undefined;
            input.value = '';
            input.remove();
            onFiles(files);
        };
        globalThis.__stapelFileDialog = finish;
        input.addEventListener('change', () => finish(Array.from(input.files || [])));
        input.addEventListener('cancel', () => finish([]));
        window.addEventListener('focus', onFocus);
        input.click();
    }""",
)
private external fun openFileInput(accept: String, multiple: Boolean, capture: String, settleMs: Int, onFiles: (JsAny) -> Unit)

@JsFun(
    """(accept, onFiles) => {
        const accepts = $ACCEPTS;
        const pick = (list) => Array.from(list || []).filter((f) => accepts(accept, f));
        const hasFiles = (t) => !!t && Array.from(t.types || []).includes('Files');
        const paste = (e) => {
            const files = pick(e.clipboardData && e.clipboardData.files);
            if (files.length) { e.preventDefault(); onFiles(files, true); }
        };
        const over = (e) => { if (hasFiles(e.dataTransfer)) { e.preventDefault(); e.dataTransfer.dropEffect = 'copy'; } };
        const drop = (e) => {
            if (!hasFiles(e.dataTransfer)) return;
            e.preventDefault();
            const files = pick(e.dataTransfer.files);
            if (files.length) onFiles(files, false);
        };
        document.addEventListener('paste', paste, true);
        document.addEventListener('dragover', over);
        document.addEventListener('drop', drop);
        return () => {
            document.removeEventListener('paste', paste, true);
            document.removeEventListener('dragover', over);
            document.removeEventListener('drop', drop);
        };
    }""",
)
private external fun listenForPictures(accept: String, onFiles: (JsAny, Boolean) -> Unit): JsAny

@JsFun("(remove) => remove()")
private external fun removeListeners(remove: JsAny)

@JsFun("(files) => files.length")
private external fun fileCount(files: JsAny): Int

@JsFun("(files, i) => files[i]")
private external fun fileAt(files: JsAny, index: Int): JsAny

@JsFun("(f) => f.arrayBuffer().then((b) => new Int8Array(b))")
private external fun fileBytes(file: JsAny): Promise<Int8Array>

@JsFun("(f) => f.name || ''")
private external fun fileName(file: JsAny): String

@JsFun("(f) => f.type || ''")
private external fun fileType(file: JsAny): String

@JsFun("(f) => URL.createObjectURL(f)")
private external fun objectUrl(file: JsAny): String
