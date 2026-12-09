package stapel.audio.platform

import stapel.audio.AudioCoordinator
import stapel.audio.AudioPlayers
import stapel.audio.AudioRecorder
import stapel.audio.AudioStorage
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
import stapel.permissions.SystemPermissions
import kotlin.time.Clock

/**
 * The platform's recorder and players, sharing one [AudioCoordinator] (one sounds at a time, the
 * session is held only while something sounds or records). Build one per app — the Koin factory
 * `stapel.audio.platform.di.audioModule()` does — and close it with the app.
 *
 * The microphone permission is answered by `stapel-permissions` (kind `Microphone`): pass the app's
 * [SystemPermissions] (the secondary constructor) so the recorder and the app's prompts share one
 * memory of refusals; without it the recorder uses the platform's permissions over the same store.
 */
public class PlatformAudio private constructor(
    platform: PlatformContext,
    lifecycle: AppLifecycle,
    clock: Clock,
    ids: IdGenerator,
    dispatchers: StapelDispatchers,
    microphone: MicrophoneAccess,
    fetcher: AudioFetcher,
    config: RecorderConfig,
    storages: AudioStorages,
) : AutoCloseable {
    /**
     * The platform audio with its own microphone permissions.
     *
     * @param fetcher turns URLs into local files ([HttpAudioFetcher]); [AudioFetcher.None] plays local files only.
     * @param storages where recordings and downloads live; the platform default when omitted.
     */
    public constructor(
        platform: PlatformContext,
        lifecycle: AppLifecycle,
        clock: Clock,
        ids: IdGenerator,
        dispatchers: StapelDispatchers,
        fetcher: AudioFetcher = AudioFetcher.None,
        config: RecorderConfig = RecorderConfig(),
        storages: AudioStorages = audioStorages(platform),
    ) : this(
        platform, lifecycle, clock, ids, dispatchers,
        PermissionsMicrophoneAccess(microphonePermissions(platform, dispatchers)), fetcher, config, storages,
    )

    /**
     * The platform audio whose microphone permission is the app's permissions layer ([permissions]).
     *
     * @param fetcher turns URLs into local files ([HttpAudioFetcher]); [AudioFetcher.None] plays local files only.
     * @param storages where recordings and downloads live; the platform default when omitted.
     */
    public constructor(
        platform: PlatformContext,
        lifecycle: AppLifecycle,
        clock: Clock,
        ids: IdGenerator,
        dispatchers: StapelDispatchers,
        permissions: SystemPermissions,
        fetcher: AudioFetcher = AudioFetcher.None,
        config: RecorderConfig = RecorderConfig(),
        storages: AudioStorages = audioStorages(platform),
    ) : this(platform, lifecycle, clock, ids, dispatchers, PermissionsMicrophoneAccess(permissions), fetcher, config, storages)

    /** The session owner shared by [recorder] and [players]. */
    public val coordinator: AudioCoordinator = AudioCoordinator(platformAudioFocus(platform), lifecycle, dispatchers.main)

    private val engineRecorder = EngineAudioRecorder(
        engine = platformRecorderEngine(platform),
        microphone = microphone,
        coordinator = coordinator,
        storage = storages.recordings,
        clock = clock,
        ids = ids,
        ioContext = dispatchers.io,
        config = config,
    )

    /** Where recordings are kept: what a recording's handle (an outbox's voice) is read and deleted through. */
    public val storage: AudioStorage = storages.recordings

    /** The microphone recorder. */
    public val recorder: AudioRecorder get() = engineRecorder

    /** The player factory. */
    public val players: AudioPlayers = EngineAudioPlayers(platformPlayerEngines(platform), fetcher, coordinator, dispatchers.io, storages.recordings)

    /** Cancels a running recording and gives the audio session back. */
    override fun close() {
        engineRecorder.close()
        coordinator.close()
    }
}

/**
 * Where audio lives.
 *
 * @property recordings new recordings (the caller deletes them after upload). Android: files in
 *   `noBackupFilesDir/stapel-audio`; iOS: `Library/Application Support/stapel-audio`; desktop:
 *   `<java.io.tmpdir>/stapel-audio/recordings`; browser: `stapel-audio/recordings` in the origin-private
 *   file system (kept across reloads).
 * @property downloads the download cache of played URLs. Android: `cacheDir/stapel-audio`; iOS:
 *   `Library/Caches/stapel-audio`; desktop: `<java.io.tmpdir>/stapel-audio/downloads`; browser:
 *   `stapel-audio/downloads` in the origin-private file system.
 */
public class AudioStorages(public val recordings: AudioStorage, public val downloads: AudioStorage)

/** The platform's default [AudioStorages]. */
public expect fun audioStorages(platform: PlatformContext): AudioStorages

internal expect fun platformAudioFocus(platform: PlatformContext): AudioFocus

internal expect fun platformRecorderEngine(platform: PlatformContext): RecorderEngine

internal expect fun platformPlayerEngines(platform: PlatformContext): PlayerEngineFactory

/** Where the files of [audioStorages] live on Android, iOS and the desktop. */
internal class AudioDirectories(val recordings: String, val downloads: String)
