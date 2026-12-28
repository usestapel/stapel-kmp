package stapel.cache.room

import android.content.Context
import stapel.result.InternalStapelApi
import stapel.runtime.sdkDeviceOnlyDirectory

/**
 * The Android cache storage: partitions under `Context.noBackupFilesDir/stapel-cache/` — not the
 * OS cache directory (the system may purge it under storage pressure) and not backed up.
 */
@OptIn(InternalStapelApi::class)
public fun RoomCacheStoreFactory(
    context: Context,
    options: RoomCacheOptions,
): RoomCacheStoreFactory =
    RoomCacheStoreFactory(sdkDeviceOnlyDirectory(context, RoomCacheStoreFactory.ROOT_NAME).substringBeforeLast('/'), options)
