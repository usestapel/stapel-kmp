package stapel.push

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import stapel.result.StapelResult

/**
 * A push SDK behind the facade. Implemented by provider artifacts (`stapel-push-firebase`); never
 * called by app or brick code, which use [PushController].
 *
 * Every implementation passes `PushProviderConformance` (stapel-push-testing) on every target: an
 * [availability] other than [ProviderAvailability.Ready] answers every call without throwing.
 */
public interface PushProvider {
    /** Stable id: `firebase`. */
    public val id: String

    /** Whether this provider can work here; read once at start. */
    public val availability: ProviderAvailability

    /** The platform the registry should record for its tokens; null where push is unsupported (desktop). */
    public val platform: DevicePlatform?

    /** True when its tokens can be registered with the backend's device registry. */
    public val transactional: Boolean

    /**
     * The current OS permission, without asking. An OS that does not answer reads
     * [PushPermission.NotDetermined] here; [knownPermission] tells the two apart.
     */
    public suspend fun permission(): PushPermission

    /**
     * The current OS permission, or null when the OS did not answer in time: nobody knows it then, so nothing
     * is asked, refused or reported on it. By default [permission], for a provider whose OS always answers.
     * The controller calls it beside its other calls, from any thread. It calls this one, not [permission]: a
     * wrapper (`object : PushProvider by inner`) that overrides [permission] overrides this one too, or the
     * controller gets the inner provider's answer.
     */
    public suspend fun knownPermission(): PushPermission? = permission()

    /** The OS's answers to permission queries, those that came after [knownPermission] gave up included. */
    public val permissionAnswers: Flow<PushPermission> get() = emptyFlow()

    /**
     * Shows the OS prompt when the permission is [PushPermission.NotDetermined]; otherwise answers
     * the current one. [provisional] asks for iOS provisional authorization (no prompt is shown);
     * ignored elsewhere.
     */
    public suspend fun requestPermission(provisional: Boolean = false): PushPermission

    /**
     * [requestPermission], or null when the OS would not say where the permission stands and so asked nobody:
     * no answer of the person's. By default [requestPermission], for a provider whose OS always answers. The
     * controller calls this one: a wrapper that overrides [requestPermission] overrides this one too.
     */
    public suspend fun requestKnownPermission(provisional: Boolean = false): PushPermission? = requestPermission(provisional)

    /** The current token, minting one when needed. */
    public suspend fun token(): StapelResult<PushToken, PushError>

    /** Invalidates the current token at the provider; the next [token] is a new one. */
    public suspend fun deleteToken(): StapelResult<Unit, PushError>

    /** Tokens the provider rotated on its own. */
    public val tokens: Flow<PushToken>

    /** Incoming notifications; buffered until first collected, so the launch notification is not lost. */
    public val events: Flow<PushEvent>

    /** What the OS shows for a notification while the app is on screen. */
    public fun setForegroundPresentation(presentation: ForegroundPresentation)

    /** Creates or updates Android notification channels; no-op elsewhere. */
    public fun ensureChannels(channels: List<PushChannelSpec>)
}
