@file:OptIn(InternalStapelApi::class)

package stapel.permissions

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.result.InternalStapelApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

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
     * @return [PermissionStatus.Unknown] when the system did not answer in time. An implementation may also
     *   just wait: [SystemPermissions] bounds the wait itself.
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
 *
 * @property statusTimeout how long [status] waits for the system. The system's prompt has no limit: a
 *   person may take any time.
 */
public class SystemPermissions(
    /** The platform. */
    public val platform: PermissionPlatform,
    private val store: PermissionPromptStore,
    public val statusTimeout: Duration = DEFAULT_STATUS_TIMEOUT,
) {
    private val lock = Mutex()
    private val questions = SystemQuestions<PermissionKind, PermissionStatus>(statusTimeout, PermissionStatus.Unknown) { kind, status ->
        if (status.allowsUse && state().answers[kind.id] != null) edit { it.withAnswer(kind, null) }
    }

    /**
     * The newest status of every kind asked about, by [status] or [request]. A kind the system has not answered
     * for reads [PermissionStatus.Unknown] here until its late answer arrives; an answer to an earlier question
     * never replaces a newer one. A kind nobody asked about is absent.
     */
    public val statuses: StateFlow<Map<PermissionKind, PermissionStatus>> = questions.answers

    /**
     * The status of [kind] now, without prompting; a status that allows use forgets a recorded refusal.
     * [PermissionStatus.Unknown] when the system has not answered within [statusTimeout]: the answer, should it
     * still come, goes to [statuses]. Nothing is asked again on its own.
     */
    public suspend fun status(kind: PermissionKind): PermissionStatus {
        val previous = state().answers[kind.id]
        return questions.ask(kind) { platform.status(kind, previous) }
    }

    /**
     * Shows the system prompt for [kind] (no own prompt: that is [Permissions.request]) and records the
     * answer: a refusal the system will ask again after is [SystemAnswer.MayAskAgain], one it will not
     * is [SystemAnswer.Final], a grant forgets both. Waits for the person as long as it takes;
     * [PermissionStatus.Unknown] when the system would not say where the permission stands.
     */
    public suspend fun request(kind: PermissionKind): PermissionStatus {
        val previous = state().answers[kind.id]
        val result = withContext(StatusLimit(statusTimeout)) { platform.request(kind, previous) }
        questions.answered(kind, result.status)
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

    /** The default limit. */
    public companion object {
        /**
         * 5 seconds. A healthy system answers in milliseconds, an iOS simulator under heavy load in two to three
         * seconds, so a slower answer is a silent system; and nobody should watch a screen wait longer.
         */
        public val DEFAULT_STATUS_TIMEOUT: Duration = 5.seconds
    }
}
