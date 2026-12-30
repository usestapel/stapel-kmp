@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.di.seller

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.koin.core.KoinApplication
import org.koin.core.parameter.parametersOf
import org.koin.dsl.module
import stapel.cache.di.cacheModule
import stapel.di.stapelKoin
import stapel.listings.StapelListings
import stapel.listings.di.listingsModule
import stapel.listings.seller.SellerConfig
import stapel.listings.seller.SellerListings
import stapel.listings.seller.presentation.ComposePresenter
import stapel.listings.seller.presentation.MyListingsPresenter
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
import kotlin.test.assertNull
import kotlin.test.assertSame

/** `listingsSellerModule()` next to `listingsModule()`, and `listingsModule()` without it. */
class SellerGraphTest {
    private fun TestScope.app(selling: Boolean): KoinApplication = stapelKoin(
        modules = listOfNotNull(
            runtimeModule(object : PlatformContext {}),
            networkModule(testEnvironment()),
            sessionModule(),
            cacheModule(),
            module { single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } } },
            listingsModule(),
            if (selling) listingsSellerModule(SellerConfig(delete = false)) else null,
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

    @Test
    fun theSellersSideAndItsPresentersResolve() = runTest {
        val app = app(selling = true)
        try {
            val seller = app.koin.get<SellerListings>()
            assertSame(seller, app.koin.get<SellerListings>())
            assertEquals(false, seller.config.delete)
            val ctx = PresenterContext(backgroundScope)
            assertEquals("7", app.koin.get<ComposePresenter> { parametersOf(ctx, "7") }.state.value.address)
            assertNull(app.koin.get<ComposePresenter> { parametersOf(ctx, "") }.state.value.address)
            assertNull(app.koin.get<MyListingsPresenter> { parametersOf(ctx) }.state.value.deleting)
        } finally {
            app.close()
        }
    }

    @Test
    fun anAppThatOnlyShowsListingsHasNoSellersSide() = runTest {
        val app = app(selling = false)
        try {
            assertNotNull(app.koin.get<StapelListings>())
            assertNull(app.koin.getOrNull<SellerListings>())
        } finally {
            app.close()
        }
    }
}
