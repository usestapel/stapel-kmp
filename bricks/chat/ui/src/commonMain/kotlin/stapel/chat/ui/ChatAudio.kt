package stapel.chat.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.audio.AudioPlayers
import stapel.audio.AudioRecorder
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * What the chat records and plays voice messages with. The app binds the platform's recorder and
 * players (`stapel-audio-platform`'s `audioModule()`); the brick never builds them.
 *
 * @property recorder records voice messages; [AudioRecorder.None] (or a recorder whose
 *   [AudioRecorder.available] is false) means no voice button is offered.
 * @property players plays voice messages; one sounds at a time (the players' own coordinator).
 * @property maxDuration the longest voice message the chat records; reaching it ends the recording and
 *   keeps it as a voice draft in the composer, exactly as an interruption does.
 * @property onOpenSettings opens the system settings page of this app (where the microphone is allowed
 *   again after a permanent refusal); null = the explanation is shown without the action.
 */
@Immutable
public class ChatAudio(
    public val recorder: AudioRecorder = AudioRecorder.None,
    public val players: AudioPlayers = AudioPlayers.None,
    public val maxDuration: Duration = DefaultMaxDuration,
    public val onOpenSettings: (() -> Unit)? = null,
) {
    init {
        require(maxDuration.isPositive()) { "ChatAudio: maxDuration must be positive, got $maxDuration" }
    }

    /** Defaults. */
    public companion object {
        /** The chat's voice-message limit: five minutes. */
        public val DefaultMaxDuration: Duration = 5.minutes

        /** No recorder, no players: no voice button; voice bubbles show their waveform and cannot play. */
        public val None: ChatAudio = ChatAudio()
    }
}

/** The audio of the subtree ([ChatAudio.None] unless the app provides one; `ChatBrick` binds the app's). */
public val LocalChatAudio: ProvidableCompositionLocal<ChatAudio> = staticCompositionLocalOf { ChatAudio.None }
