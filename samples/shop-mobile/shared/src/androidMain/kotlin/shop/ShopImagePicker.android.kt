package shop

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import kotlinx.io.asSource
import stapel.image.ImageSource
import stapel.ui.PickedImage
import stapel.ui.StapelImagePicker

/** Android: the system Photo Picker (`PickVisualMedia`, no permission; a backport below Android 13). */
@Composable
actual fun platformImagePicker(): StapelImagePicker {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) { AndroidImagePicker(resolver) }
}

private class AndroidImagePicker(private val resolver: ContentResolver) : StapelImagePicker {
    override val available: Boolean get() = true

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit {
        val latest by rememberUpdatedState(onPicked)
        val one = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> latest(listOfNotNull(uri).map { picked(it) }) }
        // PickMultipleVisualMedia refuses a limit below 2.
        val many = rememberLauncherForActivityResult(PickMultipleVisualMedia(max.coerceAtLeast(2))) { uris -> latest(uris.take(max).map { picked(it) }) }
        val request = PickVisualMediaRequest(PickVisualMedia.ImageOnly)
        return remember(max, one, many) { { if (max <= 1) one.launch(request) else many.launch(request) } }
    }

    private fun picked(uri: Uri): PickedImage {
        var name = "picture"
        var size: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        val type = resolver.getType(uri) ?: imageContentType(name)
        return PickedImage(
            source = ImageSource(name, type, size) { checkNotNull(resolver.openInputStream(uri)) { "cannot open $uri" }.asSource() },
            preview = uri.toString(),
        )
    }
}
