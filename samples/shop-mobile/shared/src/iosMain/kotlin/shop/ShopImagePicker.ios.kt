@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package shop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIApplication
import platform.UIKit.UIViewController
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_group_create
import platform.darwin.dispatch_group_enter
import platform.darwin.dispatch_group_leave
import platform.darwin.dispatch_group_notify
import stapel.image.ImageSource
import stapel.ui.PickedImage
import stapel.ui.StapelImagePicker

/** iOS: PHPicker (no photo-library permission; iOS 14+, under the 15.0 floor), images only. */
@Composable
actual fun platformImagePicker(): StapelImagePicker = IosImagePicker

private object IosImagePicker : StapelImagePicker {
    override val available: Boolean get() = true

    /** The delegate of the picker on screen (PHPickerViewController holds its delegate weakly). */
    private var active: PickerDelegate? = null

    @Composable
    override fun rememberLauncher(max: Int, onPicked: (List<PickedImage>) -> Unit): () -> Unit {
        val latest by rememberUpdatedState(onPicked)
        return remember(max) { { present(max) { latest(it) } } }
    }

    private fun present(max: Int, done: (List<PickedImage>) -> Unit) {
        val config = PHPickerConfiguration()
        config.selectionLimit = max.toLong()
        config.filter = PHPickerFilter.imagesFilter
        val picker = PHPickerViewController(configuration = config)
        val delegate = PickerDelegate { picked ->
            active = null
            done(picked)
        }
        active = delegate
        picker.delegate = delegate
        val top = topViewController() ?: return done(emptyList())
        top.presentViewController(picker, animated = true, completion = null)
    }
}

private fun topViewController(): UIViewController? {
    @Suppress("DEPRECATION")
    var top = UIApplication.sharedApplication.keyWindow?.rootViewController
    while (top?.presentedViewController != null) top = top.presentedViewController
    return top
}

private class PickerDelegate(private val done: (List<PickedImage>) -> Unit) : NSObject(), PHPickerViewControllerDelegateProtocol {
    override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
        picker.dismissViewControllerAnimated(true, completion = null)
        val results = didFinishPicking.filterIsInstance<PHPickerResult>()
        val picked = arrayOfNulls<PickedImage>(results.size)
        val group = dispatch_group_create()
        results.forEachIndexed { i, result ->
            dispatch_group_enter(group)
            // The provider's file is deleted when the handler returns: copy it into the app's temporary folder.
            result.itemProvider.loadFileRepresentationForTypeIdentifier("public.image") { url: NSURL?, _: NSError? ->
                picked[i] = url?.let { copied(it) }
                dispatch_group_leave(group)
            }
        }
        dispatch_group_notify(group, dispatch_get_main_queue()) { done(picked.filterNotNull()) }
    }
}

private fun copied(url: NSURL): PickedImage? {
    val name = url.lastPathComponent ?: "picture.jpg"
    val path = NSTemporaryDirectory() + NSUUID().UUIDString + "-" + name
    val fm = NSFileManager.defaultManager
    if (!fm.copyItemAtURL(url, NSURL.fileURLWithPath(path), null)) return null
    val size = (fm.attributesOfItemAtPath(path, null)?.get(NSFileSize) as? NSNumber)?.longLongValue
    return PickedImage(
        source = ImageSource(name, imageContentType(name), size) { SystemFileSystem.source(Path(path)) },
        preview = "file://$path",
    )
}
