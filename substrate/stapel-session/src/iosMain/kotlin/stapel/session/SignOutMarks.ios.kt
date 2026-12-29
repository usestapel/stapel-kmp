package stapel.session

import stapel.result.InternalStapelApi
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.sdkDeviceOnlyStore

/** Files in the device-only directory `stapel-session`. */
@OptIn(InternalStapelApi::class)
public actual fun platformSignOutMarks(platform: PlatformContext, dispatchers: StapelDispatchers, namespace: String): DeviceOnlyStore {
    val store = sdkDeviceOnlyStore(platform, dispatchers, "stapel-session")
    return object : DeviceOnlyStore {
        override suspend fun read(key: String): String? = store.read("$namespace.$key")

        override suspend fun write(key: String, value: String?) = store.write("$namespace.$key", value)
    }
}
