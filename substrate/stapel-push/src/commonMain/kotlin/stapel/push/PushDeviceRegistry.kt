package stapel.push

import stapel.result.StapelError
import stapel.result.StapelResult

/** The platform a device row records. */
public enum class DevicePlatform(
    /** The registry's word. */
    public val wire: String,
) {
    /** iOS. */
    Ios("ios"),

    /** Android. */
    Android("android"),

    /** A browser (an FCM web token; an installed PWA too). */
    Web("web"),
}

/**
 * One installation's device report: its push address and what it can show, as the backend's device
 * registry records it. Sent on sign-in, every start, every return to the foreground, every permission
 * change and every token rotation; the report moves the row's `last_seen` even when nothing changed.
 *
 * @property token the provider token; null only in a report of a [PushPermission.Denied] installation,
 *   which records "this installation exists and cannot show notifications".
 * @property platform the device platform.
 * @property installationId the installation id (`device_id`): one row per installation and account.
 * @property permission the OS permission now; null = not reported (the row keeps what it had).
 * @property timeZone the device's IANA time zone; null = not reported.
 * @property locale the device's BCP 47 language tag; null = not reported.
 * @property appVersion the app's version string; null = not reported.
 */
public data class PushDevice(
    public val token: PushToken?,
    public val platform: DevicePlatform,
    public val installationId: String,
    public val permission: PushPermission? = null,
    public val timeZone: String? = null,
    public val locale: String? = null,
    public val appVersion: String? = null,
) {
    init {
        require(token != null || permission == PushPermission.Denied) { "a report without a token must report permission Denied" }
    }
}

/** What the registry knows about a token. */
public enum class DeviceStatus {
    /** Registered to the caller and deliverable. */
    Registered,

    /** Registered, but the provider rejected it on a send: mint a new one. */
    Inactive,

    /** Not registered to the caller. */
    Absent,
}

/**
 * A refusal of the device registry. Each variant carries the failure it came from and answers
 * the [StapelError] members with it.
 */
public sealed interface RegistryError : StapelError {
    /** The failure as the transport or the backend reported it. */
    public val cause: StapelError

    /**
     * The token is live for another account on another installation (409).
     */
    public data class HeldByAnotherAccount(override val cause: StapelError) : RegistryError, StapelError by cause

    /**
     * The session may not hold a device (guest, 403).
     */
    public data class NotAllowed(override val cause: StapelError) : RegistryError, StapelError by cause

    /**
     * The registry refused this report as it is and will refuse it again: a report without a token
     * to a registry that requires one (a server older than the device report), or a token the
     * registry rejects. The report counts as settled; it is not retried until something changes.
     */
    public data class Rejected(override val cause: StapelError) : RegistryError, StapelError by cause

    /**
     * Anything else: transport, server, contract. Retried with backoff, then at the next trigger.
     */
    public data class Failed(override val cause: StapelError) : RegistryError, StapelError by cause
}

/**
 * The backend seam. Implemented by `stapel-notifications-push` over the notifications brick; a
 * project with another backend binds its own. Every call is made with the session's bearer.
 */
public interface PushDeviceRegistry {
    /**
     * Reports [device] for the signed-in account and the current session: registers or refreshes its
     * row (a report without a token records the installation's [PushPermission.Denied]). A field the
     * registry refuses as malformed (a time zone or locale it does not know) is the implementation's to
     * drop and resend without: a bad optional field never leaves the token unregistered.
     */
    public suspend fun register(device: PushDevice): StapelResult<Unit, RegistryError>

    /** Removes this installation's rows of the caller (tokenless ones too); answers success when there was none. */
    public suspend fun unregister(installationId: String): StapelResult<Unit, RegistryError>

    /** Whether [token] is registered to the caller and deliverable. */
    public suspend fun status(token: PushToken): StapelResult<DeviceStatus, RegistryError>
}
