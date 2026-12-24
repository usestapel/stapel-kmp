@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.search.di

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.koin.core.parameter.parametersOf
import org.koin.dsl.module
import stapel.di.stapelKoin
import stapel.mvi.PresenterContext
import stapel.network.di.networkModule
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.search.StapelSearch
import stapel.search.model.SearchQuery
import stapel.search.presentation.FilterDraftPresenter
import stapel.search.presentation.SearchPresenter
import stapel.session.RefreshOutcome
import stapel.session.TokenRefresher
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.FakeTransport
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import stapel.testing.testEnvironment

/** `searchModule()` composed with the substrate it needs, over the real network pipeline and a fake wire. */
class GraphTest {
    @Test
    fun theLibraryAndItsPresentersResolve() = runTest {
        val app = stapelKoin(
            modules = listOf(
                runtimeModule(object : PlatformContext {}),
                networkModule(testEnvironment()),
                sessionModule(),
                module { single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } } },
                searchModule(),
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
            assertNotNull(app.koin.get<StapelSearch>())
            val ctx = PresenterContext(backgroundScope)
            assertNull(app.koin.get<SearchPresenter> { parametersOf(ctx) }.state.value.query)
            assertEquals("a", app.koin.get<SearchPresenter> { parametersOf(ctx, SearchQuery(text = "a")) }.state.value.query?.text)
            assertEquals(false, app.koin.get<FilterDraftPresenter> { parametersOf(ctx) }.state.value.isOpen)
        } finally {
            app.close()
        }
    }
}
