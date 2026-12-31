package stapel.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import stapel.audio.engine.AudioFocus
import stapel.audio.engine.AudioFocusLease
import stapel.audio.engine.AudioPurpose
import stapel.runtime.AppLifecycle
import stapel.runtime.AppPhase
import kotlin.coroutines.CoroutineContext

/**
 * The one owner of the audio session for a recorder and its players: whoever sounds or records holds
 * it, and only one does. A player that starts pauses the one that sounded (and releases its platform
 * player); a recording pauses every player and refuses playback until it ends; the session (iOS
 * `AVAudioSession`, Android audio focus) is held only while someone sounds or records, and given back
 * when nobody does. A lost session or the app going to the background interrupts the holder.
 *
 * Build one per app and hand it to the [EngineAudioRecorder] and [EngineAudioPlayers] that share the
 * device (the platform module's Koin factory does).
 *
 * @param focus the platform session.
 * @param lifecycle the app's foreground / background phase.
 * @param context a single-threaded context every recorder and player of this coordinator also runs on:
 *   the app's `StapelDispatchers.main`.
 */
public class AudioCoordinator(
    private val focus: AudioFocus,
    private val lifecycle: AppLifecycle,
    internal val context: CoroutineContext,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + context)
    private var owner: Participant? = null
    private var leasePurpose: AudioPurpose? = null
    private var lease: AudioFocusLease? = null
    private var leaseGeneration = 0
    private var lastPlayer: Participant? = null

    /** The app has been in front: before that, [AppPhase.Background] may only mean that nothing was reported yet. */
    private var wasInFront = lifecycle.phase.value == AppPhase.Foreground

    init {
        scope.launch {
            lifecycle.phase.collect { if (inBackground()) owner?.interrupted(Interruption.Background) }
        }
    }

    /** Whether the app left the foreground; false while it has not been there. On the coordinator's context. */
    internal fun inBackground(): Boolean {
        val phase = lifecycle.phase.value
        if (phase == AppPhase.Foreground) wasInFront = true
        return wasInFront && phase == AppPhase.Background
    }

    /** Whether someone holds the session now. */
    public val busy: Boolean get() = owner != null

    /**
     * Takes the session for [participant]; on the coordinator's context. A hand-over between two players
     * keeps the platform session active (no deactivate / activate glitch); a change of purpose re-takes it.
     */
    internal fun claim(participant: Participant, purpose: AudioPurpose): Claim {
        if (owner === participant && lease != null && leasePurpose == purpose) return Claim.Granted
        val current = owner
        if (current != null && current !== participant) {
            if (leasePurpose == AudioPurpose.Recording) return Claim.Recording
            owner = null
            current.yielded()
        }
        val last = lastPlayer
        if (last != null && last !== participant && last !== current) last.yielded()
        lastPlayer = if (purpose == AudioPurpose.Playback) participant else null
        if (lease == null || leasePurpose != purpose) {
            dropLease()
            val generation = leaseGeneration
            lease = focus.acquire(purpose) { interruption ->
                scope.launch { if (leaseGeneration == generation) owner?.interrupted(interruption) }
            } ?: return Claim.Refused
            leasePurpose = purpose
        }
        owner = participant
        return Claim.Granted
    }

    /** Gives the session back when [participant] holds it; on the coordinator's context. */
    internal fun release(participant: Participant) {
        if (owner === participant) dropLease()
    }

    /** [release], and [participant] is no longer the player to yield on the next claim. */
    internal fun forget(participant: Participant) {
        release(participant)
        if (lastPlayer === participant) lastPlayer = null
    }

    private fun dropLease() {
        leaseGeneration++
        lease?.release()
        lease = null
        leasePurpose = null
        owner = null
    }

    /** Stops watching the lifecycle and gives the session back. */
    override fun close() {
        scope.launch { dropLease() }.invokeOnCompletion { scope.cancel() }
    }

    internal enum class Claim { Granted, Recording, Refused }

    /** A recorder or player taking part; called on the coordinator's context. */
    internal interface Participant {
        /** The session was lost or the app went to the background: pause or finish. */
        fun interrupted(interruption: Interruption)

        /** Another participant took over: stop sounding and free platform resources. */
        fun yielded()
    }
}
