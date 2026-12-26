package stapel.cache.room

import stapel.runtime.deviceOnlyDirectory

/**
 * The iOS cache storage: partitions under Application Support `/stapel-cache/`, a device-only directory
 * (excluded from backup). Not the Caches directory: the system may purge it.
 */
public fun RoomCacheStoreFactory(options: RoomCacheOptions): RoomCacheStoreFactory =
    RoomCacheStoreFactory(deviceOnlyDirectory(RoomCacheStoreFactory.ROOT_NAME).substringBeforeLast('/'), options)
