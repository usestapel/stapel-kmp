package stapel.tasks.ui

import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.dsl.module
import stapel.app.di.stapelApp
import stapel.navigation.resolveNav
import stapel.runtime.PlatformContext
import stapel.session.RefreshOutcome
import stapel.session.TokenRefresher
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.tasks.StapelTasks
import stapel.tasks.TasksPermission
import stapel.tasks.ui.di.TasksBrick
import stapel.testing.FakeApiTransport
import stapel.testing.testEnvironment
import stapel.wire.ApiTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `TasksBrick()` is the whole kanban wiring of an app. */
class TasksBrickTest {
    @Test
    fun theDescriptorAloneWiresTheDomainNavigationAndStrings() {
        val app = stapelApp(PlatformContext()) {
            environment(testEnvironment())
            bricks(TasksBrick(permission = MutableStateFlow(TasksPermission.View)))
            overrides(module {
                single<TokenVault> { InMemoryTokenVault() }
                single<ApiTransport> { FakeApiTransport() }
                single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("test") } }
            })
            global(false)
        }
        app.use {
            assertEquals(TasksPermission.View, it.koin.get<StapelTasks>().config.permission.value)
            assertEquals(listOf(TASKS_UI_ARTIFACT), it.contributions.map { c -> c.manifest.artifact })
            assertTrue(it.strings.t(TasksStrings.BoardsTitle) != TasksStrings.BoardsTitle.key, "the bundle is registered")
        }
    }

    @Test
    fun theAddressCarriesTheBoardAndTheOpenCard() {
        val nav = resolveNav(listOf(tasksNavContribution("0", {}, {}).manifest))
        assertEquals(mapOf("boardId" to "b1"), nav.addressOf(BoardRoute("b1"))?.path)
        assertEquals(emptyMap(), nav.addressOf(BoardRoute("b1"))?.query)
        assertEquals(mapOf("task" to listOf("t1")), nav.addressOf(BoardRoute("b1", "t1"))?.query)
    }
}
