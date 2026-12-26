package stapel.session

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import stapel.runtime.IdGenerator
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

/**
 * A random id for this installation, sent as `device_id` on auth operations (the backend keys its
 * per-device OTP cooldown and guest dedup on it). Created on first use; survives sign-out (it is
 * deliberately not in the token vault, so signing out cannot reset a cooldown); new after a
 * reinstall; never a hardware identifier.
 */
public interface InstallationIdentity {
    /** The id, creating and storing it on first use. */
    public suspend fun deviceId(): String
}

/**
 * The platform store: Android a file under `noBackupFilesDir`, iOS a file in a directory excluded from backups
 * (`Application Support/stapel-session`), neither restored onto another device; desktop a file next to the token
 * vault. An id an earlier build kept in iOS's `NSUserDefaults` moves over unchanged, once (`sessionModule()` does it at start).
 */
public expect fun platformInstallationIdentity(
    platform: PlatformContext,
    dispatchers: StapelDispatchers,
    ids: IdGenerator,
    namespace: String = "stapel.session",
): InstallationIdentity

/** The namespaces the SDK's own modules keep an id under. */
internal val SDK_NAMESPACES: List<String> = listOf("stapel.session", "stapel.auth", "stapel.push")

internal fun installationIdKey(namespace: String): String = "$namespace.installation-id"

/** Takes the SDK's ids an earlier build left where a device backup carries them out of there; iOS only, nothing elsewhere. */
internal expect suspend fun moveEarlierInstallationIds(platform: PlatformContext, dispatchers: StapelDispatchers)

/** Shared logic over a two-function store. */
internal class StoredInstallationIdentity(
    private val ids: IdGenerator,
    private val load: suspend () -> String?,
    private val save: suspend (String) -> Unit,
) : InstallationIdentity {
    private val lock = Mutex()
    private var cached: String? = null

    override suspend fun deviceId(): String = lock.withLock {
        cached ?: (load()?.takeIf { it.isNotBlank() } ?: ids.uuid().also { save(it) }).also { cached = it }
    }
}
