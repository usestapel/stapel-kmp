package stapel.runtime

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSFileManager
import platform.Foundation.NSLog
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.fsync
import platform.posix.open
import platform.posix.rename
import stapel.result.InternalStapelApi

/**
 * The absolute path of `Library/Application Support/`[name], created when absent and marked excluded from iCloud and
 * computer backups (`NSURLIsExcludedFromBackupKey`). The mark is on the directory and covers everything in it, made
 * before or later; it is set on every call, so a directory that existed without it gets it too. A new directory in the
 * old one's place has no mark: call this again rather than recreating it yourself. Keep there what must not leave the
 * device; `docs/device-storage.md` has the rule and what the SDK itself keeps.
 *
 * @param name a directory name of your own (one starting with `stapel` is the SDK's and is rejected), or a few joined by `/`.
 */
@OptIn(InternalStapelApi::class)
public fun deviceOnlyDirectory(name: String): String = sdkDeviceOnlyDirectory(requireAppDirectoryName(name))

/** [deviceOnlyDirectory] for the SDK's own modules, whose names start with `stapel`. */
@OptIn(ExperimentalForeignApi::class)
@InternalStapelApi
public fun sdkDeviceOnlyDirectory(name: String): String {
    val manager = NSFileManager.defaultManager
    val support = manager.URLsForDirectory(NSApplicationSupportDirectory, NSUserDomainMask).firstOrNull() as? NSURL
    val path = "${support?.path ?: error("Application Support has no file path")}/${requireDirectoryName(name)}"
    val url = NSURL.fileURLWithPath(path, isDirectory = true)
    manager.createDirectoryAtURL(url, withIntermediateDirectories = true, attributes = null, error = null)
    if (!url.setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)) {
        NSLog("stapel.runtime: a device-only directory could not be excluded from backups; the next start tries again")
    }
    return path
}

/** The [DeviceOnlyStore] in [deviceOnlyDirectory] `name`: one file per key, readable from the first unlock after a restart. */
@OptIn(InternalStapelApi::class)
public fun deviceOnlyStore(platform: PlatformContext, dispatchers: StapelDispatchers, name: String): DeviceOnlyStore =
    sdkDeviceOnlyStore(platform, dispatchers, requireAppDirectoryName(name))

/** [deviceOnlyStore] for the SDK's own modules, whose names start with `stapel`. */
@InternalStapelApi
public fun sdkDeviceOnlyStore(platform: PlatformContext, dispatchers: StapelDispatchers, name: String): DeviceOnlyStore {
    requireDirectoryName(name)
    return FileDeviceOnlyStore({ sdkDeviceOnlyDirectory(name) }, FoundationTextFiles, dispatchers.io)
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, InternalStapelApi::class)
internal object FoundationTextFiles : TextFiles {
    override fun read(path: String): String? {
        val data = NSData.dataWithContentsOfFile(path)
            ?: return if (NSFileManager.defaultManager.fileExistsAtPath(path)) error("cannot read $path") else null
        return NSString.create(data, NSUTF8StringEncoding)?.toString()
            ?: throw NotTextException("not UTF-8 text: $path", data.toBytes().decodeToString())
    }

    private fun NSData.toBytes(): ByteArray = bytes?.reinterpret<ByteVar>()?.readBytes(length.toInt()) ?: ByteArray(0)

    override fun replace(path: String, temporary: String, text: String) {
        val data = NSString.create(string = text).dataUsingEncoding(NSUTF8StringEncoding) ?: error("not encodable as UTF-8")
        // The protection class is named: an app whose default is stricter still reads the store while locked.
        check(data.writeToFile(temporary, NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, null)) { "cannot write $temporary" }
        val descriptor = open(temporary, O_RDONLY)
        if (descriptor >= 0) {
            fsync(descriptor)
            close(descriptor)
        }
        check(rename(temporary, path) == 0) { "could not replace $path" }
    }

    override fun delete(path: String) {
        val manager = NSFileManager.defaultManager
        check(manager.removeItemAtPath(path, null) || !manager.fileExistsAtPath(path)) { "could not delete $path" }
    }
}
