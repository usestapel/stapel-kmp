@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.chat.di

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.koin.core.annotation.KoinInternalApi
import org.koin.dsl.module
import stapel.cache.di.cacheModule
import stapel.chat.StapelChat
import stapel.chat.presentation.ThreadPresenter
import stapel.di.stapelKoin
import stapel.mvi.PresenterContext
import stapel.network.di.networkModule
import stapel.realtime.di.realtimeModule
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.session.RefreshOutcome
import stapel.session.TokenRefresher
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.FakeTransport
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import stapel.testing.testEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals

/** `chatModule()` composed with the substrate it needs. */
class GraphTest {
    @OptIn(KoinInternalApi::class)
    @Test
    fun everyBindingResolves() = runTest {
        val app = stapelKoin(
            modules = listOf(
                runtimeModule(object : PlatformContext {}),
                networkModule(testEnvironment()),
                sessionModule(),
                cacheModule(),
                realtimeModule(),
                module { single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } } },
                chatModule(),
            ),
            overrides = listOf(
                testOverridesModule(
                    appScope = backgroundScope,
                    dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
                    transport = FakeTransport(),
                    vault = InMemoryTokenVault(),
                ),
            ),
            global = false,
        )
        try {
            val koin = app.koin
            val definitions = koin.instanceRegistry.instances.values.map { it.beanDefinition }.distinct()
                .filter { it.scopeQualifier == koin.scopeRegistry.rootScope.scopeQualifier && it.kind == org.koin.core.definition.Kind.Singleton }
            for (d in definitions) koin.get<Any>(d.primaryType, d.qualifier)
            assertEquals(null, koin.get<StapelChat>().viewer)
            koin.get<ThreadPresenter> { org.koin.core.parameter.parametersOf(PresenterContext(backgroundScope), "c1") }
        } finally {
            app.close()
        }
    }
}
