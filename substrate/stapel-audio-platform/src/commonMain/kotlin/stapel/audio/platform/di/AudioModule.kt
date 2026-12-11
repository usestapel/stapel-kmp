package stapel.audio.platform.di

import org.koin.core.module.Module
import org.koin.core.scope.Scope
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
import stapel.config.StapelEnvironment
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
): Module = buildAudioModule(config, { authHosts }, { baseUrl })

/**
 * [audioModule] with the hosts and the base URL read from the bound [StapelEnvironment] (`networkModule(environment)`)
 * when the audio is first injected, not when the module is built: an app whose environment is chosen at runtime
 * (a flavour, a staging switch) binds nothing by hand.
 *
 * @param authModules the environment modules (`environment.modules`, e.g. `"cdn"`) whose hosts receive the
 *   session's bearer; null (the default) = every endpoint the environment names, its default included.
 *   An empty set sends no token.
 * @param baseUrlModule the module whose endpoint resolves host-relative audio URLs; null = the environment's
 *   default endpoint (no base URL when it has none).
 * @throws IllegalStateException at injection naming `networkModule(environment)` when no environment is bound, or
 *   naming the module when [authModules] / [baseUrlModule] names one the environment has no endpoint for.
 */
public fun environmentAudioModule(
    authModules: Set<String>? = null,
    baseUrlModule: String? = null,
    config: RecorderConfig = RecorderConfig(),
): Module = buildAudioModule(
    config,
    { audioHostsOf(environment(), authModules) },
    { environment().let { env -> if (baseUrlModule != null) env.endpoint(baseUrlModule).baseUrl else env.defaultEndpoint?.baseUrl } },
)

private fun Scope.environment(): StapelEnvironment =
    getOrNull<StapelEnvironment>() ?: error("environmentAudioModule(): no StapelEnvironment is bound; add networkModule(environment), or use audioModule(authHosts, baseUrl)")

internal fun audioHostsOf(environment: StapelEnvironment, modules: Set<String>?): Set<String> {
    val endpoints = if (modules == null) environment.modules.map(environment::endpoint) + listOfNotNull(environment.defaultEndpoint) else modules.map(environment::endpoint)
    return endpoints.map { it.host.lowercase() }.toSet()
}

private fun buildAudioModule(config: RecorderConfig, authHosts: Scope.() -> Set<String>, baseUrl: Scope.() -> String?): Module = module {
    single<AudioFetcher> {
        val transport = getOrNull<HttpTransport>() ?: return@single AudioFetcher.None
        val hosts = authHosts()
        val auth = if (hosts.isEmpty()) null else AudioAuth(sessionAuthenticator("audioModule(authHosts)"), hosts)
        HttpAudioFetcher(transport, auth, audioStorages(get<PlatformContext>()).downloads, get<StapelDispatchers>().io, baseUrl = baseUrl())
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
