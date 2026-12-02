package stapel.permissions

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The system half of the layer, implemented per platform by `stapel-permissions-platform` (and by a
 * browser implementation later). Every call answers; nothing throws for a kind the platform does not
 * know (it is [PermissionStatus.Unsupported]).
 */
public interface PermissionPlatform {
    /**
     * The status of [kind] now, without prompting.
     *
     * @param previous the system's last refusal of [kind] as recorded by the layer, null when it was
     *   never asked (or granted since). Android needs it: without having asked once it cannot tell
     *   "never asked" from "refused for good"; other platforms may ignore it.
     */
    public suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus

    /**
     * Shows the system prompt for [kind] when the system will show one, and answers the status after it.
     * Never opens the settings. When no prompt could be shown (no screen to show it on, already
     * decided) it answers the status with [PermissionRequestResult.prompted] false.
     */
    public suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult

    /** Opens the system settings where [kind] can be changed (the app's page at least); false when it could not. */
    public suspend fun openSettings(kind: PermissionKind): Boolean

    /** Holder of [None]. */
    public companion object {
        /** No platform: every kind is [UnsupportedReason.NoSuchPermission], nothing opens. */
        public val None: PermissionPlatform = NoPlatform
    }
}

/**
 * What [PermissionPlatform.request] did.
 *
 * @property status the status after the request.
 * @property prompted the system was actually asked (a prompt was shown, or the system answered a real request).
 */
public data class PermissionRequestResult(val status: PermissionStatus, val prompted: Boolean)

private object NoPlatform : PermissionPlatform {
    private val none = PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission)

    override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus = none

    override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult =
        PermissionRequestResult(none, prompted = false)

    override suspend fun openSettings(kind: PermissionKind): Boolean = false
}

/**
 * The system permissions with the layer's memory of past refusals: status and the bare system prompt,
 * no own prompt. What adapters use (`stapel-audio`'s `MicrophoneAccess`, `stapel-push`'s provider) and
 * what [Permissions] is built on. One per app over one [PermissionPromptStore].
 */
public class SystemPermissions(
    /** The platform. */
    public val platform: PermissionPlatform,
    private val store: PermissionPromptStore,
) {
    private val lock = Mutex()

    /** The status of [kind] now, without prompting; a status that allows use forgets a recorded refusal. */
    public suspend fun status(kind: PermissionKind): PermissionStatus {
        val previous = state().answers[kind.id]
        val status = platform.status(kind, previous)
        if (previous != null && status.allowsUse) edit { it.withAnswer(kind, null) }
        return status
    }

    /**
     * Shows the system prompt for [kind] (no own prompt: that is [Permissions.request]) and records the
     * answer: a refusal the system will ask again after is [SystemAnswer.MayAskAgain], one it will not
     * is [SystemAnswer.Final], a grant forgets both.
     */
    public suspend fun request(kind: PermissionKind): PermissionStatus {
        val previous = state().answers[kind.id]
        val result = platform.request(kind, previous)
        val answer = when (result.status) {
            is PermissionStatus.Granted, is PermissionStatus.Unsupported -> null
            PermissionStatus.CanAsk -> if (result.prompted) SystemAnswer.MayAskAgain else previous
            PermissionStatus.Denied -> if (result.prompted) SystemAnswer.Final else previous
            else -> previous
        }
        if (answer != previous) edit { it.withAnswer(kind, answer) }
        return result.status
    }

    /** Opens the system settings for [kind]. */
    public suspend fun openSettings(kind: PermissionKind): Boolean = platform.openSettings(kind)

    internal suspend fun state(): PermissionPromptState = lock.withLock { store.load() }

    /** Read-modify-write of the stored state, serialized with every other writer of this instance. */
    internal suspend fun edit(change: (PermissionPromptState) -> PermissionPromptState): PermissionPromptState = lock.withLock {
        val before = store.load()
        val after = change(before)
        if (after != before) store.save(after)
        after
    }
}
