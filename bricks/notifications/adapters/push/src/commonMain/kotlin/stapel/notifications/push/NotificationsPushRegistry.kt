package stapel.notifications.push

import stapel.notifications.api.NotificationsApi
import stapel.notifications.api.model.DeviceTokenRequest
import stapel.notifications.api.model.DeviceUnregisterRequest
import stapel.notifications.api.model.Permission
import stapel.push.DeviceStatus
import stapel.push.PushDevice
import stapel.push.PushDeviceRegistry
import stapel.push.PushPermission
import stapel.push.PushToken
import stapel.push.RegistryError
import stapel.push.ReportField
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.transportFailureOrNull

/**
 * stapel-push's device registry over the notifications brick (the device report of stapel-notifications
 * 0.35; older servers ignore the report's fields): `POST devices/ {token, platform, device_id, permission,
 * timezone, locale, app_version}` (the session comes from the access token's claim; `token` left out in a
 * report of a denied installation), `POST devices/unregister/ {device_id}` (the token never travels in a
 * URL), and `GET devices/` matched by `token_fingerprint` for the status.
 */
public class NotificationsPushRegistry(private val api: NotificationsApi) : PushDeviceRegistry {
    /**
     * `POST devices/`. 400 `invalid_timezone` / `invalid_locale` for a field the report carries → invalid
     * field (the controller drops it and resends); 409 → held by another account; 403 → not allowed; a 400
     * to a report without a token (a server older than the device report) or one naming `token`, and a
     * 404/405/410 (no device registry on this server) → rejected (settled); anything else → failed.
     */
    override suspend fun register(device: PushDevice): StapelResult<Unit, RegistryError> =
        when (val r = api.registerDeviceToken(request(device))) {
            is StapelResult.Ok -> StapelResult.Ok(Unit)
            is StapelResult.Err -> StapelResult.Err(reportError(device, r.error))
        }

    private fun request(device: PushDevice) = DeviceTokenRequest(
        platform = device.platform.wire,
        token = device.token?.value,
        deviceId = device.installationId,
        permission = when (device.permission) {
            PushPermission.Granted, PushPermission.Provisional -> Permission.Granted
            PushPermission.Denied -> Permission.Denied
            PushPermission.NotDetermined -> Permission.UnknownValue
            PushPermission.Unsupported, null -> null
        },
        timezone = device.timeZone,
        locale = device.locale,
        appVersion = device.appVersion?.take(DeviceTokenRequest.APP_VERSION_MAX_LENGTH),
    )

    private fun reportError(device: PushDevice, error: StapelError): RegistryError {
        val code = error.code.value
        return when {
            code == INVALID_TIMEZONE && device.timeZone != null -> RegistryError.InvalidField(ReportField.TimeZone, error)
            code == INVALID_LOCALE && device.locale != null -> RegistryError.InvalidField(ReportField.Locale, error)
            error.status == 400 && (device.token == null || namesToken(error)) -> RegistryError.Rejected(error)
            error.status in NO_REGISTRY -> RegistryError.Rejected(error)
            else -> registryError(error)
        }
    }

    private fun namesToken(error: StapelError): Boolean = error.params["field"] == "token" || error.params["token"] != null

    /** `POST devices/unregister/ {device_id}`; a 404 (nothing registered) is success. */
    override suspend fun unregister(installationId: String): StapelResult<Unit, RegistryError> =
        when (val r = api.unregisterPushDevice(DeviceUnregisterRequest(deviceId = installationId))) {
            is StapelResult.Ok -> StapelResult.Ok(Unit)
            // Nothing registered for this installation: what the caller wanted.
            is StapelResult.Err -> if (r.error.status == 404) StapelResult.Ok(Unit) else StapelResult.Err(registryError(r.error))
        }

    /** `GET devices/`, matched by `token_fingerprint`. */
    override suspend fun status(token: PushToken): StapelResult<DeviceStatus, RegistryError> =
        when (val r = api.listDeviceTokens()) {
            is StapelResult.Ok -> {
                val row = r.value.firstOrNull { it.tokenFingerprint == token.fingerprint }
                StapelResult.Ok(
                    when {
                        row == null -> DeviceStatus.Absent
                        row.isActive -> DeviceStatus.Registered
                        else -> DeviceStatus.Inactive
                    },
                )
            }
            is StapelResult.Err -> StapelResult.Err(registryError(r.error))
        }

    private companion object {
        const val INVALID_TIMEZONE = "error.400.invalid_timezone"
        const val INVALID_LOCALE = "error.400.invalid_locale"

        /** A server without the device registry (the push devices feature off): asking again changes nothing. */
        val NO_REGISTRY = setOf(404, 405, 410)
    }

    private fun registryError(error: StapelError): RegistryError = when {
        // The request was refused as another account's: it says nothing about the token.
        error.transportFailureOrNull() is TransportFailure.Unauthenticated -> RegistryError.Failed(error)
        error.status == 409 -> RegistryError.HeldByAnotherAccount(error)
        error.status == 403 -> RegistryError.NotAllowed(error)
        else -> RegistryError.Failed(error)
    }
}
