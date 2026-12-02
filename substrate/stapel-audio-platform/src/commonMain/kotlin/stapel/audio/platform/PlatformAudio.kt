package stapel.audio.platform

import stapel.audio.AudioCoordinator
import stapel.audio.AudioPlayers
import stapel.audio.AudioRecorder
import stapel.audio.EngineAudioPlayers
import stapel.audio.EngineAudioRecorder
import stapel.audio.RecorderConfig
import stapel.audio.engine.AudioFetcher
import stapel.audio.engine.AudioFocus
import stapel.audio.engine.MicrophoneAccess
import stapel.audio.engine.PlayerEngineFactory
import stapel.audio.engine.RecorderEngine
import stapel.runtime.AppLifecycle
import stapel.runtime.IdGenerator
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import kotlin.time.Clock

/**
 * The platform's recorder and players, sharing one [AudioCoordinator] (one sounds at a time, the
 * session is held only while something sounds or records). Build one per app — the Koin factory
 * `stapel.audio.platform.di.audioModule()` does — and close it with the app.
 *
 * @param fetcher turns URLs into local files ([HttpAudioFetcher]); [AudioFetcher.None] plays local files only.
 * @param directories where recordings and downloads live; the platform default when omitted.
 */
public class PlatformAudio(
    platform: PlatformContext,
    lifecycle: AppLifecycle,
    clock: Clock,
    ids: IdGenerator,
    dispatchers: StapelDispatchers,
    fetcher: AudioFetcher = AudioFetcher.None,
    config: RecorderConfig = RecorderConfig(),
    directories: AudioDirectories = audioDirectories(platform),
) : AutoCloseable {
    /** The session owner shared by [recorder] and [players]. */
    public val coordinator: AudioCoordinator = AudioCoordinator(platformAudioFocus(platform), lifecycle, dispatchers.main)

    private val engineRecorder = EngineAudioRecorder(
        engine = platformRecorderEngine(platform),
        microphone = platformMicrophoneAccess(platform),
        coordinator = coordinator,
        directory = directories.recordings,
        clock = clock,
        ids = ids,
        ioContext = dispatchers.io,
        config = config,
    )

    /** The microphone recorder. */
    public val recorder: AudioRecorder get() = engineRecorder

    /** The player factory. */
    public val players: AudioPlayers = EngineAudioPlayers(platformPlayerEngines(platform), fetcher, coordinator, dispatchers.io)

    /** Cancels a running recording and gives the audio session back. */
    override fun close() {
        engineRecorder.close()
        coordinator.close()
    }
}

/**
 * Where audio files live.
 *
 * @property recordings new recordings (the caller deletes them after upload). Android: `noBackupFilesDir/stapel-audio`;
 *   iOS: `Library/Application Support/stapel-audio`; desktop: `<java.io.tmpdir>/stapel-audio/recordings`.
 * @property downloads the download cache of played URLs. Android: `cacheDir/stapel-audio`;
 *   iOS: `Library/Caches/stapel-audio`; desktop: `<java.io.tmpdir>/stapel-audio/downloads`.
 */
public class AudioDirectories(public val recordings: String, public val downloads: String)

/** The platform's default [AudioDirectories]. */
public expect fun audioDirectories(platform: PlatformContext): AudioDirectories

internal expect fun platformAudioFocus(platform: PlatformContext): AudioFocus

internal expect fun platformRecorderEngine(platform: PlatformContext): RecorderEngine

internal expect fun platformMicrophoneAccess(platform: PlatformContext): MicrophoneAccess

internal expect fun platformPlayerEngines(platform: PlatformContext): PlayerEngineFactory
