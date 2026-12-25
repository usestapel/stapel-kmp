package stapel.chat.ui.demo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import stapel.audio.AudioFailure
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.audio.AudioPlayer
import stapel.audio.AudioPlayers
import stapel.audio.AudioRecorder
import stapel.audio.AudioSource
import stapel.audio.MicPermission
import stapel.audio.PlaybackSpeed
import stapel.audio.PlaybackState
import stapel.audio.RecordedAudio
import stapel.audio.StartOutcome
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.model.OutboxEntry
import stapel.chat.model.OutboxVoice
import stapel.chat.ui.ChatAudio
import stapel.chat.ui.ChatVoiceState
import stapel.chat.ui.LocalChatAudio
import stapel.chat.ui.ThreadScreen
import stapel.chat.ui.VoiceHint
import stapel.chat.ui.VoicePhase
import stapel.showcase.Story
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A recorder that offers the voice button and records nothing (stories have no microphone). */
private object StoryRecorder : AudioRecorder {
    override val available: Boolean get() = true
    override val format: AudioFileFormat get() = AudioFileFormat.M4aAac

    override suspend fun permission(): MicPermission = MicPermission.Granted

    override suspend fun requestPermission(): MicPermission = MicPermission.Granted

    override suspend fun start(): StartOutcome = StartOutcome.Failed(AudioFailure.Unsupported("stories do not record"))
}

/**
 * Players handed out already in a state, in creation order: a thread composes its newest bubble first,
 * so [states] lists the voices newest first. Stories never sound, so nothing else changes them.
 */
private class OpenedPlayers(private val states: List<PlaybackState>) : AudioPlayers {
    private var handed = 0
    override val available: Boolean get() = true
    override val speedSupported: Boolean get() = true

    override fun create(): AudioPlayer = OpenedPlayer(states.getOrElse(handed++) { PlaybackState.Idle })
}

private class OpenedPlayer(initial: PlaybackState) : AudioPlayer {
    override val state: StateFlow<PlaybackState> = MutableStateFlow(initial)
    override val speed: StateFlow<PlaybackSpeed> = MutableStateFlow(PlaybackSpeed.OneAndHalf)

    override fun play(source: AudioSource) = Unit

    override fun pause() = Unit

    override fun seekTo(position: Duration) = Unit

    override fun setSpeed(speed: PlaybackSpeed) = Unit

    override fun stop() = Unit

    override fun close() = Unit
}

private val S = ChatSamples

/** The backend's waveform strip of a voice message (a transparent PNG; the bubble tints it). */
private const val WAVEFORM: String = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAMgAAAAgCAYAAABXTzdxAAAA7ElEQVR42u3bQRKEMAhEUe9/abyAC8ehEgjvV/U+tjQpE7wuAADQg3gQIBgvBAiGkKT4iD+Krms4FMA3/9CwG0eCvGd+HdeJI1nTDgg0lk0F1zEcGeuftOOWC8nqblfZtFggu27xZ1mxwGqFVmG9b9ffrbAqeNZi64tihVY5HHFAYbV/nhgm3tTYtcq++6BH4/hATCASECIBIRIQouUf8YzwkU4/nHIxwYmfY14Xhe6LXBQaNTFqYtRk2/CiYUXDioYVN6MjGncXDN3QD1OJ/o3FL7feM78SDLTzzQoK7Hp85JOgAIIiGAAAnM4N1PNyGx5mYbwAAAAASUVORK5CYII="

private val levels: List<Float> = List(48) { i -> (0.25f + 0.75f * kotlin.math.abs(kotlin.math.sin(i * 0.55f) * kotlin.math.cos(i * 0.21f))).coerceIn(0f, 1f) }

private fun url(n: Int) = "https://cdn.example/audio/demo$n.m4a"

private fun voice(n: Int, durationMs: Int, preview: Boolean = true) = AttachmentResponse(
    key = "audio/demo$n", type = "audio", mime = "audio/mp4", durationMs = durationMs, href = url(n),
    previewB64 = if (preview) WAVEFORM else null, previewKind = if (preview) "waveform" else null,
)

private fun recording(path: String, duration: Duration): RecordedAudio =
    RecordedAudio(AudioHandle(path), AudioFileFormat.M4aAac, duration, duration.inWholeSeconds * 12_000, levels, 100.milliseconds, demoStorage)

private val demoStorage = AudioStorage.memory("demo")

/** Players that are all idle: no shared counter, the same answer for every story and render. */
private object IdlePlayers : AudioPlayers {
    override val available: Boolean get() = true
    override val speedSupported: Boolean get() = true

    override fun create(): AudioPlayer = OpenedPlayer(PlaybackState.Idle)
}

private val idleAudio = ChatAudio(recorder = StoryRecorder, players = IdlePlayers, onOpenSettings = {})

@Composable
private fun Voice(audio: ChatAudio = idleAudio, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalChatAudio provides audio, content = content)
}

private fun voiceStory(id: String, title: String, states: List<StoryState> = emptyList(), content: @Composable StoryScope.() -> Unit): Story =
    Story(id, title, "Voice", StoryKind.Screen, states = states, covers = setOf(StoryTarget.Screen("Thread")), content = content)

private val ru = listOf(StoryState.Default, StoryState("ru", "Russian", locale = "ru"))

private val recordable = S.thread(messages = S.directMessages.take(5)).copy(canRecord = true)

private val voiceMessages = S.directMessages.take(3) + listOf(
    S.message(8, S.ANA, "", S.now - 30.minutes, attachments = listOf(voice(1, 14_000))),
    S.message(9, S.ME, "", S.now - 20.minutes, attachments = listOf(voice(2, 6_000, preview = false))).copy(clientMsgId = "cid-9"),
    S.message(10, S.ANA, "", S.now - 10.minutes, attachments = listOf(voice(3, 42_000))),
)

private val pendingVoice = OutboxEntry(
    clientMsgId = "p-voice", conversationId = "c-ana", body = "", createdAt = S.now - 1.minutes, accountId = "me",
    voice = OutboxVoice("demo/voice-1.m4a", "voice-1.m4a", "audio/mp4", 48_000, 4_000, levels),
)

/** The voice stories: the button, a recording held, cancel armed, locked, a draft, the bubbles. */
internal val voiceStories: List<Story> = listOf(
    voiceStory("thread.voice_idle", "Thread, the voice button in the send button's place", ru) {
        Voice { ThreadScreen(recordable, { event(it.toString()) }, { event("back") }) }
    },
    voiceStory("thread.voice_recording", "Thread, recording while held", ru) {
        Voice { ThreadScreen(recordable, { event(it.toString()) }, { event("back") }, voice = ChatVoiceState.preview(VoicePhase.Recording, 4_210.milliseconds)) }
    },
    voiceStory("thread.voice_cancel_armed", "Thread, recording with the cancel armed") {
        Voice {
            ThreadScreen(
                recordable, { event(it.toString()) }, { event("back") },
                voice = ChatVoiceState.preview(VoicePhase.Recording, 7_520.milliseconds, slide = ChatVoiceState.CANCEL_SLIDE, cancelArmed = true),
            )
        }
    },
    voiceStory("thread.voice_locked", "Thread, recording locked (hands-free)", ru) {
        Voice { ThreadScreen(recordable, { event(it.toString()) }, { event("back") }, voice = ChatVoiceState.preview(VoicePhase.Locked, 12_340.milliseconds)) }
    },
    voiceStory("thread.voice_draft", "Thread, an interrupted recording kept as a draft", ru) {
        Voice { ThreadScreen(recordable.copy(voiceDraft = recording("demo/draft.m4a", 9.seconds)), { event(it.toString()) }, { event("back") }) }
    },
    voiceStory("thread.voice_permission", "Thread, the microphone refused for good", ru) {
        Voice { ThreadScreen(recordable, { event(it.toString()) }, { event("back") }, voice = ChatVoiceState.preview(hint = VoiceHint.NeedsSettings)) }
    },
    voiceStory("thread.voice_bubbles", "Thread, voice messages: server waveform, own recording, sending", ru) {
        Voice {
            ThreadScreen(
                S.thread(messages = voiceMessages, pending = listOf(pendingVoice), peerRead = 9)
                    .copy(canRecord = true, localVoices = mapOf("cid-9" to OutboxVoice("demo/gone.m4a", "v.m4a", "audio/mp4", 1, 6_000, levels))),
                { event(it.toString()) }, { event("back") },
            )
        }
    },
    voiceStory("thread.voice_playing", "Thread, a voice message playing at 1.5×, another paused") {
        val players = remember {
            OpenedPlayers(
                listOf(
                    PlaybackState.Playing(AudioSource.Url(url(3)), 17.seconds, 42.seconds),
                    PlaybackState.Idle,
                    PlaybackState.Paused(AudioSource.Url(url(1)), 9.seconds, 14.seconds),
                ),
            )
        }
        Voice(ChatAudio(recorder = StoryRecorder, players = players)) {
            ThreadScreen(S.thread(messages = voiceMessages, peerRead = 9).copy(canRecord = true), { event(it.toString()) }, { event("back") })
        }
    },
    voiceStory("thread.voice_failed", "Thread, voice messages that cannot play: a failed load, a format this device cannot play") {
        val players = remember {
            OpenedPlayers(
                listOf(
                    PlaybackState.Failed(AudioSource.Url(url(3)), AudioFailure.Http(404)),
                    PlaybackState.Idle,
                    PlaybackState.Failed(AudioSource.Url(url(1)), AudioFailure.Unsupported("m4a")),
                ),
            )
        }
        Voice(ChatAudio(recorder = StoryRecorder, players = players)) {
            ThreadScreen(S.thread(messages = voiceMessages, peerRead = 9).copy(canRecord = true), { event(it.toString()) }, { event("back") })
        }
    },
)
