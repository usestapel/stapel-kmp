package stapel.cache.room

import stapel.result.InternalStapelApi
import stapel.runtime.sdkDeviceOnlyDirectory

/**
 * The iOS cache storage: partitions under Application Support `/stapel-cache/`, a device-only directory
 * (excluded from backup). Not the Caches directory: the system may purge it.
 */
@OptIn(InternalStapelApi::class)
public fun RoomCacheStoreFactory(options: RoomCacheOptions): RoomCacheStoreFactory =
    RoomCacheStoreFactory(sdkDeviceOnlyDirectory(RoomCacheStoreFactory.ROOT_NAME).substringBeforeLast('/'), options)
