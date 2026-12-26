package stapel.session

import kotlinx.coroutines.CancellationException
import platform.Foundation.NSUserDefaults
import stapel.result.InternalStapelApi
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.IdGenerator
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.moveToDeviceOnly
import stapel.runtime.sdkDeviceOnlyStore

@OptIn(InternalStapelApi::class)
public actual fun platformInstallationIdentity(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    ids: IdGenerator,
    namespace: String,
): InstallationIdentity =
    installationIdentity(ids, sessionStore(platform, dispatchers), NSUserDefaults.standardUserDefaults, namespace)

@OptIn(InternalStapelApi::class)
private fun sessionStore(platform: PlatformContext, dispatchers: StapelDispatchers): DeviceOnlyStore =
    sdkDeviceOnlyStore(platform, dispatchers, "stapel-session")

@OptIn(InternalStapelApi::class)
private suspend fun moveInstallationId(store: DeviceOnlyStore, defaults: NSUserDefaults, key: String): String? =
    moveToDeviceOnly(store, key, old = { defaults.stringForKey(key) }, removeOld = { defaults.removeObjectForKey(key) })

/** Ids under another namespace of an app's own move when they are first asked for. */
internal actual suspend fun moveEarlierInstallationIds(platform: PlatformContext, dispatchers: StapelDispatchers) {
    for (namespace in SDK_NAMESPACES) {
        moveInstallationId(sessionStore(platform, dispatchers), NSUserDefaults.standardUserDefaults, installationIdKey(namespace))
    }
}

/**
 * The id in [store]. An id an earlier build kept in [defaults] (which a backup carries) moves over as it is: a restore
 * onto another device looks the same from here as an update of this one, and a new id would reset cooldowns on every
 * update.
 */
internal fun installationIdentity(ids: IdGenerator, store: DeviceOnlyStore, defaults: NSUserDefaults, namespace: String): InstallationIdentity {
    val key = installationIdKey(namespace)
    return StoredInstallationIdentity(
        ids,
        load = { moveInstallationId(store, defaults, key) },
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
