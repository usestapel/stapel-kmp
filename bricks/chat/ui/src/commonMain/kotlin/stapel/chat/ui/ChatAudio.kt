package stapel.chat.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.audio.AudioPlayers
import stapel.audio.AudioRecorder
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionScenario
import stapel.permissions.Permissions
import stapel.permissions.PromptTexts
import stapel.permissions.ScenarioPurpose
import stapel.permissions.microphone.Microphone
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
 *   again after a permanent refusal); null = the explanation is shown without the action. Used only
 *   without [permissions]: with the layer its refusal step opens the settings.
 * @property permissions the app's permissions layer (`stapel-permissions-platform`'s `permissionsModule()`),
 *   or null. With it the voice button asks through [voiceScenario] (`permissions.request`): the layer draws
 *   its own prompt and refusal step, and the chat adds a line only where that ends without a word: a refusal of the
 *   system prompt, settings that could not be opened, a microphone nobody can ask for. Without it the
 *   recorder's own permission API is used (a system prompt, then the explanation with [onOpenSettings]).
 * @property voiceScenario the scenario the voice button requests through [permissions] ([ChatVoicePermission]).
 */
@Immutable
public class ChatAudio(
    public val recorder: AudioRecorder = AudioRecorder.None,
    public val players: AudioPlayers = AudioPlayers.None,
    public val maxDuration: Duration = DefaultMaxDuration,
    public val onOpenSettings: (() -> Unit)? = null,
    public val permissions: Permissions? = null,
    public val voiceScenario: PermissionScenario = ChatVoicePermission,
) {
    init {
        require(maxDuration.isPositive()) { "ChatAudio: maxDuration must be positive, got $maxDuration" }
    }

    internal fun recordingWith(recorder: AudioRecorder): ChatAudio =
        ChatAudio(recorder, players, maxDuration, onOpenSettings, permissions, voiceScenario)

    /** Defaults. */
    public companion object {
        /** The chat's voice-message limit: five minutes. */
        public val DefaultMaxDuration: Duration = 5.minutes

        /** No recorder, no players: no voice button; voice bubbles show their waveform and cannot play. */
        public val None: ChatAudio = ChatAudio()
    }
}

/**
 * The voice button's permission scenario: `chat.voice`, the microphone, essential (the person pressed the
 * button; asked on every press, never suppressed by a cooldown). Its copy is this library's, under the
 * layer's key scheme (`stapel.permissions.chat.voice.<step>.<part>`, [ChatUiBundle], en and ru); a part it
 * does not override falls back to the layer's microphone copy.
 */
public val ChatVoicePermission: PermissionScenario = PermissionScenario(
    id = "chat.voice",
    kind = PermissionKind.Microphone,
    purpose = ScenarioPurpose.Essential,
    texts = PromptTexts.keys("chat.voice"),
)

/** The audio of the subtree ([ChatAudio.None] unless the app provides one; `ChatBrick` binds the app's). */
public val LocalChatAudio: ProvidableCompositionLocal<ChatAudio> = staticCompositionLocalOf { ChatAudio.None }
