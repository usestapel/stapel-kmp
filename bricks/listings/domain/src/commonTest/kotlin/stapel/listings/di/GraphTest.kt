@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.di

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.koin.core.parameter.parametersOf
import org.koin.dsl.module
import stapel.cache.di.cacheModule
import stapel.di.stapelKoin
import stapel.listings.StapelListings
import stapel.listings.presentation.FavouritesPresenter
import stapel.listings.presentation.HeartsPresenter
import stapel.listings.presentation.ListingPresenter
import stapel.mvi.PresenterContext
import stapel.network.di.networkModule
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
import kotlin.test.assertNotNull

/** `listingsModule()` composed with the substrate it needs, over the real network pipeline and a fake wire. */
class GraphTest {
    @Test
    fun theLibraryAndItsPresentersResolve() = runTest {
        val app = stapelKoin(
            modules = listOf(
                runtimeModule(object : PlatformContext {}),
                networkModule(testEnvironment()),
                sessionModule(),
                cacheModule(),
                module { single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } } },
                listingsModule(),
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
            assertNotNull(app.koin.get<StapelListings>())
            val ctx = PresenterContext(backgroundScope)
            assertEquals(false, app.koin.get<FavouritesPresenter> { parametersOf(ctx) }.state.value.empty)
            assertEquals(null, app.koin.get<HeartsPresenter> { parametersOf(ctx) }.state.value.favouriteError)
            assertEquals("7", app.koin.get<ListingPresenter> { parametersOf(ctx, "7") }.state.value.address)
        } finally {
            app.close()
        }
    }
}
