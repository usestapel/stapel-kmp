package stapel.permissions

/** Where a permission stands, as data. Read without prompting by [PermissionPlatform.status]. */
public sealed interface PermissionStatus {
    /**
     * Allowed.
     *
     * @property limits what the person allowed less than everything; empty = full access.
     */
    public data class Granted(val limits: Set<GrantLimit> = emptySet()) : PermissionStatus

    /** Not granted, and the system will show its prompt when asked. */
    public data object CanAsk : PermissionStatus

    /** Refused, and the system will not ask again: only the system settings can change it. */
    public data object Denied : PermissionStatus

    /** Blocked by a policy (parental controls, a device profile): neither a prompt nor the person's settings help. */
    public data object Restricted : PermissionStatus

    /**
     * This platform has no such permission or needs none: a flow treats it as granted ([allowsUse] is true).
     *
     * @property reason which of the two, or that the OS gates it undetectably.
     */
    public data class Unsupported(val reason: UnsupportedReason) : PermissionStatus

    /**
     * The app is not set up for this kind: the declaration the system requires before it may ask is
     * missing (an iOS `Info.plist` usage description, an Android manifest entry). Asking anyway would
     * crash (iOS terminates the app) or silently fail (Android), so nothing is asked. An app bug, named.
     *
     * @property missing the keys or manifest permissions to add.
     */
    public data class Misconfigured(val missing: List<String>) : PermissionStatus

    /**
     * The system did not answer in time ([SystemPermissions.statusTimeout]): neither a refusal nor "not asked
     * yet". Show no prompt and no refusal on it, and hold nothing up for it: ask again on the person's next act
     * or on return to the foreground, or follow [SystemPermissions.statuses], where a late answer arrives.
     */
    public data object Unknown : PermissionStatus
}

/** A partial grant. */
public enum class GrantLimit {
    /** Only the items the person selected (iOS limited photos / contacts, Android 14 partial media access). */
    LimitedSelection,

    /** Approximate location only. */
    Approximate,

    /** iOS provisional notifications: delivered quietly to the notification centre. */
    Provisional,

    /** Write-only access (iOS calendar). */
    WriteOnly,
}

/** Why a status is [PermissionStatus.Unsupported]. */
public enum class UnsupportedReason {
    /** The platform needs no permission for this (Android photo picker, notifications on desktop JVMs without a tray API). */
    NotNeeded,

    /** The platform has no such permission or capability (App Tracking Transparency on Android). */
    NoSuchPermission,

    /**
     * The operating system gates it, but this runtime can neither read nor request it (the
     * microphone and camera of a JVM app on macOS: the OS asks on first use, the JDK has no API).
     */
    Undetectable,
}

/** True when a feature may go ahead: [PermissionStatus.Granted] (with any limits) or [PermissionStatus.Unsupported]. */
public val PermissionStatus.allowsUse: Boolean
    get() = this is PermissionStatus.Granted || this is PermissionStatus.Unsupported

/**
 * What the system said the last time it was asked for a kind, kept in [PermissionPromptState] because
 * Android cannot tell "never asked" from "refused for good" without having asked once.
 */
public enum class SystemAnswer {
    /** Refused, and the system will show its prompt again. */
    MayAskAgain,

    /** Refused for good (or the prompt was shown and the system answered without one). */
    Final,
}
