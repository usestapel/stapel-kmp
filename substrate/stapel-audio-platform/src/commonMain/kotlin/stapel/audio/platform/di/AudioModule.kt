package stapel.audio.platform.di

import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.dsl.onClose
import stapel.audio.AudioPlayers
import stapel.audio.AudioRecorder
import stapel.audio.AudioStorage
import stapel.audio.RecorderConfig
import stapel.audio.engine.AudioFetcher
import stapel.audio.platform.AudioAuth
import stapel.audio.platform.HttpAudioFetcher
import stapel.audio.platform.PlatformAudio
import stapel.audio.platform.audioStorages
import stapel.network.HttpTransport
import stapel.permissions.SystemPermissions
import stapel.network.di.sessionAuthenticator
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

/**
 * The platform audio's Koin module: binds [PlatformAudio] (closed with the application), its
 * [AudioRecorder], [AudioPlayers] and recordings [AudioStorage] (the chat's outbox reads voice through it), and an [HttpAudioFetcher] as the [AudioFetcher] when an
 * `HttpTransport` is bound (`networkModule()`); without one, players take local files only.
 *
 * Needs `runtimeModule()`. The microphone permission is the bound `SystemPermissions` (`permissionsModule()`)
 * when there is one, else the platform's own over the same store. The session's bearer goes to [authHosts] only (bare host names: the app's API
 * and media hosts), through the bound `RequestAuthenticator` (`sessionModule()`, or `noSessionsModule()`'s none;
 * neither bound fails with that fix named); empty = no token. [baseUrl] (the app's backend) resolves host-relative
 * audio URLs, such as an attachment's `href`.
 */
public fun audioModule(
    authHosts: Set<String> = emptySet(),
    config: RecorderConfig = RecorderConfig(),
    baseUrl: String? = null,
): Module = module {
    single<AudioFetcher> {
        val transport = getOrNull<HttpTransport>() ?: return@single AudioFetcher.None
        val auth = if (authHosts.isEmpty()) null else AudioAuth(sessionAuthenticator("audioModule(authHosts)"), authHosts)
        HttpAudioFetcher(transport, auth, audioStorages(get<PlatformContext>()).downloads, get<StapelDispatchers>().io, baseUrl = baseUrl)
    }
    single<PlatformAudio> {
        val permissions = getOrNull<SystemPermissions>()
        if (permissions != null) {
            PlatformAudio(get(), get(), get(), get(), get(), permissions, fetcher = get(), config = config)
        } else {
            PlatformAudio(get(), get(), get(), get(), get(), fetcher = get(), config = config)
        }
    } onClose { it?.close() }
    single<AudioRecorder> { get<PlatformAudio>().recorder }
    single<AudioPlayers> { get<PlatformAudio>().players }
    single<AudioStorage> { get<PlatformAudio>().storage }
}
