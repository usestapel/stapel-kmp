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
 *   input's `cancel` event; a browser without it answers nothing). `capture` is not set: on a phone it would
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

@JsFun(
    """(accept, multiple, capture, onFiles) => {
        const input = document.createElement('input');
        input.type = 'file';
        input.accept = accept;
        input.multiple = multiple;
        if (capture) input.setAttribute('capture', capture);
        input.setAttribute('data-stapel-image-picker', '');
        input.style.display = 'none';
        document.body.appendChild(input);
        let done = false;
        const finish = (files) => { if (done) return; done = true; input.remove(); onFiles(files); };
        input.addEventListener('change', () => finish(Array.from(input.files || [])));
        input.addEventListener('cancel', () => finish([]));
        input.click();
    }""",
)
/**
 * Opens the browser's file dialog — or, with `capture` (`environment` / `user`) on a phone, its camera — through a
 * hidden `<input type="file">` clicked at once: called synchronously from a tap, the click is inside the person's
 * gesture, which iOS Safari requires. `onFiles` gets the chosen files (an empty array on cancel).
 */
internal external fun openFileDialog(accept: String, multiple: Boolean, capture: String, onFiles: (JsAny) -> Unit)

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
