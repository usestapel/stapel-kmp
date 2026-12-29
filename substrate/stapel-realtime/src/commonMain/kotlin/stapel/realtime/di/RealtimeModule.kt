package stapel.realtime.di

import kotlinx.coroutines.CoroutineScope
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.config.StapelEnvironment
import stapel.di.StapelQualifiers
import stapel.network.CredentialOrigins
import stapel.network.ExpectedAccountServices
import stapel.network.RequestAuthenticator
import stapel.network.di.apiOrigins
import stapel.network.di.sessionAuthenticator
import stapel.realtime.CredentialExpiry
import stapel.realtime.RealtimeClient
import stapel.realtime.RealtimeConfig
import stapel.realtime.RealtimeDependencies
import stapel.realtime.RealtimeTransport
import stapel.realtime.platformRealtimeTransport
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Binds the platform [RealtimeTransport] (unless the app bound one) and one [RealtimeClient] on the app
 * scope, authenticated by the bound [RequestAuthenticator]: `sessionModule()`'s, or [RequestAuthenticator.None]
 * when the app declares `noSessionsModule()` (sockets without a credential). Neither bound fails with that fix named.
 * Sockets are renewed ahead of their bearer's expiry as a bound [CredentialExpiry] answers it (default:
 * the JWT's `exp`). Needs `runtimeModule()`.
 *
 * @param origins where sockets may open; null (the default) = the endpoints of the bound [StapelEnvironment]
 *   (`networkModule(environment)`). A realtime host the environment does not name is added with
 *   `apiOrigins(environment, extraOrigins = setOf("https://rt.example.com"))`.
 * @throws IllegalStateException at injection when neither [origins] nor an environment is given.
 */
public fun realtimeModule(config: RealtimeConfig = RealtimeConfig(), origins: CredentialOrigins? = null): Module = module {
    single<RealtimeTransport> { platformRealtimeTransport() }
    single<RealtimeClient> {
        val clock = get<Clock>()
        RealtimeClient(
            RealtimeDependencies(
                transport = get(),
                authenticator = sessionAuthenticator("realtimeModule()"),
                origins = origins ?: getOrNull<StapelEnvironment>()?.let { apiOrigins(it) }
                    ?: error("realtimeModule(): no StapelEnvironment is bound; add networkModule(environment), or pass origins"),
                scope = get<CoroutineScope>(StapelQualifiers.AppScope),
                clock = clock,
                random = Random(clock.now().toEpochMilliseconds()),
                credentialExpiry = getOrNull<CredentialExpiry>() ?: CredentialExpiry.Jwt,
                expectedAccount = getOrNull<ExpectedAccountServices>(),
                logger = getOrNull<StapelLogger>() ?: NoopLogger,
            ),
            config,
        )
    }
}
