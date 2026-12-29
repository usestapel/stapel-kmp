package stapel.push

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import stapel.permissions.GrantLimit
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionOutcome
import stapel.permissions.PermissionScenario
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.SuppressReason
import stapel.permissions.SystemPermissions
import stapel.permissions.UnsupportedReason
import stapel.permissions.granted
import stapel.permissions.notifications.Notifications
import stapel.permissions.notifications.NotificationsProvisional
import stapel.result.StapelResult

/**
 * This provider with its notification permission answered by the permissions layer ([system], kinds
 * `PermissionKind.Notifications` and `PermissionKind.NotificationsProvisional`): one prompt mechanism
 * for the whole app instead of the provider's own. Everything else is the provider's. A provider that
 * is not [ProviderAvailability.Ready] keeps answering as it does. `pushModule()` applies it when a
 * [SystemPermissions] is bound.
 */
public fun PushProvider.withPermissions(system: SystemPermissions): PushProvider =
    this as? PermissionsPushProvider ?: PermissionsPushProvider(this, system)

/**
 * A [PushRationale] that is the layer's prompt for [scenario] (a `PermissionKind.Notifications`
 * scenario): `enable()` shows it (our prompt, then the system's, then the refusal step when due) and
 * continues only when notifications were granted.
 */
public fun permissionsPushRationale(permissions: Permissions, scenario: PermissionScenario): PushRationale {
    require(scenario.kind == PermissionKind.Notifications) { "scenario '${scenario.id}' asks for ${scenario.kind}, not notifications" }
    return LayerRationale(permissions, scenario)
}

/** The layer's prompt as the rationale; the controller also learns that the system did not answer. */
internal class LayerRationale(private val permissions: Permissions, private val scenario: PermissionScenario) : PushRationale {
    override suspend fun explain(): Boolean = proceed() == true

    /** [explain], null when the system did not say where the permission stands: no "not now" of the person's. */
    suspend fun proceed(): Boolean? {
        val outcome = permissions.request(scenario)
        return if (outcome == PermissionOutcome.Suppressed(SuppressReason.NoAnswer)) null else outcome.granted
    }
}

/** The layer's status as push's permission word; null when the system did not answer. */
internal fun PermissionStatus.toPush(provisional: PermissionStatus? = null): PushPermission? = when (this) {
    PermissionStatus.Unknown -> null
    is PermissionStatus.Granted -> if (GrantLimit.Provisional in limits) PushPermission.Provisional else PushPermission.Granted
    PermissionStatus.CanAsk -> {
        val quiet = provisional as? PermissionStatus.Granted
        when {
            provisional == PermissionStatus.Unknown -> null
            quiet != null && GrantLimit.Provisional in quiet.limits -> PushPermission.Provisional
            else -> PushPermission.NotDetermined
        }
    }
    PermissionStatus.Denied, PermissionStatus.Restricted, is PermissionStatus.Misconfigured -> PushPermission.Denied
    is PermissionStatus.Unsupported -> if (reason == UnsupportedReason.NotNeeded) PushPermission.Granted else PushPermission.Unsupported
}

private class PermissionsPushProvider(
    private val delegate: PushProvider,
    private val system: SystemPermissions,
) : PushProvider {
    private val ready get() = delegate.availability == ProviderAvailability.Ready

    override val id: String get() = delegate.id
    override val availability: ProviderAvailability get() = delegate.availability
    override val platform: DevicePlatform? get() = delegate.platform
    override val transactional: Boolean get() = delegate.transactional
    override val tokens: Flow<PushToken> get() = delegate.tokens
    override val events: Flow<PushEvent> get() = delegate.events

    override suspend fun permission(): PushPermission = if (ready) knownPermission() ?: PushPermission.NotDetermined else delegate.permission()

    override suspend fun knownPermission(): PushPermission? =
        if (ready) read(system.status(PermissionKind.Notifications)) else delegate.knownPermission()

    // iOS provisional authorization reads "can ask" for full notifications: ask the quiet kind too.
    private suspend fun read(status: PermissionStatus): PushPermission? =
        status.toPush(if (status == PermissionStatus.CanAsk) system.status(PermissionKind.NotificationsProvisional) else null)

    /** The quiet kind is asked once when only the full one has answered; its answer comes back here. */
    override val permissionAnswers: Flow<PushPermission>
        get() = if (!ready) delegate.permissionAnswers else system.statuses
            .map { it[PermissionKind.Notifications] to it[PermissionKind.NotificationsProvisional] }
            .distinctUntilChanged()
            .mapNotNull { (full, quiet) ->
                if (full == PermissionStatus.CanAsk && quiet == null) {
                    system.status(PermissionKind.NotificationsProvisional)
                    null
                } else {
                    full?.toPush(quiet)
                }
            }

    override suspend fun requestPermission(provisional: Boolean): PushPermission =
        if (ready) requestKnownPermission(provisional) ?: PushPermission.NotDetermined else delegate.requestPermission(provisional)

    override suspend fun requestKnownPermission(provisional: Boolean): PushPermission? {
        if (!ready) return delegate.requestKnownPermission(provisional)
        // The request's own status: the person has answered, the system need not be asked once more.
        val status = system.request(if (provisional) PermissionKind.NotificationsProvisional else PermissionKind.Notifications)
        return read(status)
    }

    override suspend fun token(): StapelResult<PushToken, PushError> = delegate.token()

    override suspend fun deleteToken(): StapelResult<Unit, PushError> = delegate.deleteToken()

    override fun setForegroundPresentation(presentation: ForegroundPresentation) = delegate.setForegroundPresentation(presentation)

    override fun ensureChannels(channels: List<PushChannelSpec>) = delegate.ensureChannels(channels)
}
