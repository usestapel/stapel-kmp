package stapel.runtime

import android.content.Context
import stapel.result.InternalStapelApi
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * The absolute path of `Context.noBackupFilesDir/`[name], created when absent: Android leaves that directory out of
 * Auto Backup and device-to-device transfer whatever the app's manifest says. Keep there what must not leave the
 * device; `docs/device-storage.md` has the rule and what the SDK itself keeps.
 *
 * @param name a directory name of your own (one starting with `stapel` is the SDK's and is rejected), or a few joined by `/`.
 */
@OptIn(InternalStapelApi::class)
public fun deviceOnlyDirectory(context: Context, name: String): String = sdkDeviceOnlyDirectory(context, requireAppDirectoryName(name))

/** [deviceOnlyDirectory] for the SDK's own modules, whose names start with `stapel`. */
@InternalStapelApi
public fun sdkDeviceOnlyDirectory(context: Context, name: String): String =
    File(context.noBackupFilesDir, requireDirectoryName(name)).apply { mkdirs() }.absolutePath

/** The [DeviceOnlyStore] in [deviceOnlyDirectory] `name`: one file per key. */
@OptIn(InternalStapelApi::class)
public fun deviceOnlyStore(platform: PlatformContext, dispatchers: StapelDispatchers, name: String): DeviceOnlyStore =
    sdkDeviceOnlyStore(platform, dispatchers, requireAppDirectoryName(name))

/** [deviceOnlyStore] for the SDK's own modules, whose names start with `stapel`. */
@InternalStapelApi
public fun sdkDeviceOnlyStore(platform: PlatformContext, dispatchers: StapelDispatchers, name: String): DeviceOnlyStore {
    requireDirectoryName(name)
    return FileDeviceOnlyStore({ sdkDeviceOnlyDirectory(platform.application, name) }, JavaTextFiles, dispatchers.io)
}

internal object JavaTextFiles : TextFiles {
    override fun read(path: String): String? = File(path).let { if (it.exists()) it.readText() else null }

    override fun replace(path: String, temporary: String, text: String) {
        val beside = File(temporary)
        FileOutputStream(beside).use {
            it.write(text.encodeToByteArray())
            it.fd.sync()
        }
        if (!beside.renameTo(File(path))) throw IOException("could not replace $path")
    }

    override fun delete(path: String) {
        val file = File(path)
        if (!file.delete() && file.exists()) throw IOException("could not delete $path")
    }
}
