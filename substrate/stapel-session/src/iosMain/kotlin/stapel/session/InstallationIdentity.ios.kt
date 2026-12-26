package stapel.session

import kotlinx.coroutines.CancellationException
import platform.Foundation.NSUserDefaults
import stapel.result.InternalStapelApi
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.IdGenerator
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.deviceOnlyStore
import stapel.runtime.moveToDeviceOnly

public actual fun platformInstallationIdentity(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    ids: IdGenerator,
    namespace: String,
): InstallationIdentity =
    installationIdentity(ids, deviceOnlyStore(platform, dispatchers, "stapel-session"), NSUserDefaults.standardUserDefaults, namespace)

/**
 * The id in [store]. An id an earlier build kept in [defaults] (which a backup carries) moves over as it is: a restore
 * onto another device looks the same from here as an update of this one, and a new id would reset cooldowns on every
 * update.
 */
@OptIn(InternalStapelApi::class)
internal fun installationIdentity(ids: IdGenerator, store: DeviceOnlyStore, defaults: NSUserDefaults, namespace: String): InstallationIdentity {
    val key = "$namespace.installation-id"
    return StoredInstallationIdentity(
        ids,
        load = { moveToDeviceOnly(store, key, old = { defaults.stringForKey(key) }, removeOld = { defaults.removeObjectForKey(key) }) },
        save = { id ->
            try {
                store.write(key, id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A full disk keeps nobody from signing in: the id lasts for the process, the next one makes another.
            }
        },
    )
}
