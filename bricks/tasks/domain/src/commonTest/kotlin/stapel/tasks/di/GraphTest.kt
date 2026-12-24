@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.tasks.di

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.koin.core.parameter.parametersOf
import org.koin.dsl.module
import stapel.cache.di.cacheModule
import stapel.di.stapelKoin
import stapel.mvi.PresenterContext
import stapel.network.di.networkModule
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.session.RefreshOutcome
import stapel.session.TokenRefresher
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.tasks.TasksPermission
import stapel.tasks.presentation.BoardPresenter
import stapel.tasks.presentation.BoardsPresenter
import stapel.tasks.presentation.TaskPresenter
import stapel.testing.FakeTransport
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import stapel.testing.testEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals

/** `tasksModule()` composed with the substrate it needs, over the real network pipeline and a fake wire. */
class GraphTest {
    @Test
    fun theLibraryAndItsPresentersResolveWithoutAWorkspaceBound() = runTest {
        val app = stapelKoin(
            modules = listOf(
                runtimeModule(object : PlatformContext {}), networkModule(testEnvironment()), sessionModule(), cacheModule(),
                module { single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } } },
                tasksModule(permission = MutableStateFlow(TasksPermission.Edit)),
            ),
            overrides = listOf(
                testOverridesModule(
                    appScope = backgroundScope, dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
                    transport = FakeTransport(), vault = InMemoryTokenVault(),
                ),
            ),
            global = false,
        )
        try {
            val ctx = PresenterContext(backgroundScope)
            assertEquals(null, app.koin.get<BoardsPresenter> { parametersOf(ctx) }.state.value.workspace)
            assertEquals(TasksPermission.Edit, app.koin.get<BoardPresenter> { parametersOf(ctx, "b") }.state.value.permission)
            assertEquals("t", app.koin.get<TaskPresenter> { parametersOf(ctx, "b", "t") }.state.value.taskId)
        } finally {
            app.close()
        }
    }
}
