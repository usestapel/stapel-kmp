@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.categories.di

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.koin.core.parameter.parametersOf
import org.koin.dsl.module
import stapel.cache.di.cacheModule
import stapel.categories.StapelCategories
import stapel.categories.model.CategoryShelf
import stapel.categories.presentation.CategoryPresenter
import stapel.categories.presentation.ShelfPresenter
import stapel.di.stapelKoin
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

/** `categoriesModule()` composed with the substrate it needs, over the real network pipeline and a fake wire. */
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
                categoriesModule(),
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
            assertNotNull(app.koin.get<StapelCategories>())
            val ctx = PresenterContext(backgroundScope)
            assertEquals(CategoryShelf.Featured, app.koin.get<ShelfPresenter> { parametersOf(ctx, CategoryShelf.Featured) }.state.value.shelf)
            assertEquals("a", app.koin.get<CategoryPresenter> { parametersOf(ctx, "a") }.state.value.slug)
        } finally {
            app.close()
        }
    }
}
