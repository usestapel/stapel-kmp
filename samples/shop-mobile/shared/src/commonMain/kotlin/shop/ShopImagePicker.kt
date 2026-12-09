package shop

import androidx.compose.runtime.Composable
import stapel.ui.StapelImagePicker

/**
 * The platform's picture picker, which the app provides (`LocalStapelImagePicker`; the chat's attach
 * button shows only when one is available): Android the system Photo Picker (no permission), iOS
 * PHPicker (no permission, iOS 14+), desktop a file dialog, the web stapel-ui's BrowserImagePicker. The
 * reference implementation an app copies.
 */
@Composable
expect fun platformImagePicker(): StapelImagePicker

/** The MIME type of a picture file by its extension (null when unknown: the uploader sniffs the bytes). */
internal fun imageContentType(fileName: String): String? = when (fileName.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "heic" -> "image/heic"
    "heif" -> "image/heif"
    "bmp" -> "image/bmp"
    else -> null
}
