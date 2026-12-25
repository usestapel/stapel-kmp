package stapel.tasks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import stapel.cache.ManagedStapelCache
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.i18n.StapelStrings
import stapel.i18n.CoreUiBundle
import stapel.navigation.DestinationId
import stapel.navigation.FlowId
import stapel.navigation.NavState
import stapel.navigation.Navigator
import stapel.navigation.ResolvedDestination
import stapel.navigation.ResultKey
import stapel.navigation.Route
import stapel.navigation.SlotId
import stapel.navigation.StackEntry
import stapel.navigation.compose.ScreenScope
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.runtime.Analytics
import stapel.tasks.StapelTasks
import stapel.tasks.TasksConfig
import stapel.tasks.TasksPermission
import stapel.tasks.api.TasksApiClient
import stapel.tasks.api.model.BoardCardsResponse
import stapel.tasks.api.model.BoardResponse
import stapel.tasks.api.model.BoardVocabularyResponse
import stapel.tasks.api.model.ColumnResponse
import stapel.tasks.api.model.TaskResponse
import stapel.tasks.presentation.TaskField
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelAnalytics
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

/** The destinations over the real presenters: what the address opens and what the app is told. */
@OptIn(ExperimentalTestApi::class)
class BindingsTest {
    private class Moves : Navigator {
        val went = mutableListOf<Route>()
        override val state: StateFlow<NavState> get() = error("not read")
        override fun navigate(route: Route, singleTop: Boolean, duplicate: Boolean) {
            went += route
        }
        override fun replace(route: Route, twoPane: Boolean) {
            went += route
        }
        override fun back(): Boolean = false
        override fun backTo(id: DestinationId, inclusive: Boolean): Boolean = false
        override fun replaceAll(route: Route) = error("not used")
        override fun selectTab(id: DestinationId) = error("not used")
        override fun open(uri: String): Boolean = false
        override fun <T : Any> backWithResult(key: ResultKey<T>, value: T) = error("not used")
        override fun <T : Any> results(key: ResultKey<T>): Flow<T> = error("not used")
        override fun finishFlow(flow: FlowId?): Boolean = false
        override fun <T : Any> finishFlowWithResult(key: ResultKey<T>, value: T, flow: FlowId?): Boolean = false
    }

    private val moves = Moves()
    private val tracked = mutableListOf<String>()
    private val told = mutableListOf<String>()
    private val callbacks = TasksCallbacks(
        onBoardCreated = { told += "created ${it.id}" },
        onOpenTaskChange = { board, task -> told += "open $board $task" },
        onOpenTaskRefused = { told += "refused ${it.reason}" },
    )
    private val transport = FakeApiTransport()

    private val scope = object : ScreenScope {
        override val navigator: Navigator get() = moves
        override val destination: ResolvedDestination get() = error("not read")
        override val entry: StackEntry get() = error("not read")

        @Composable
        override fun PageSlot(slot: SlotId, modifier: Modifier) = Unit
    }

    private val analytics = object : Analytics {
        override fun track(event: String, props: Map<String, String>) {
            tracked += event
        }
        override fun page(name: String, props: Map<String, String>) = Unit
        override fun identify(userHash: String?) = Unit
    }

    private val columns = listOf("todo", "done").mapIndexed { i, key ->
        ColumnResponse(id = key, boardId = "b", key = key, name = key, nameKey = "", order = i, category = "active")
    }
    private val board = BoardResponse(id = "b", workspaceId = null, name = "Release", slug = "release", columns = columns)
    private val card = TaskResponse(id = "1", boardId = "b", column = "todo", category = "active", position = "1", title = "Card", description = "", creatorId = null)

    init {
        fun value(id: String, value: Any) = transport.on("tasks_api_v1_$id") { FakeAnswer.Value(value) }
        value("boards_presets_retrieve", BoardVocabularyResponse())
        value("boards_list", listOf(board))
        value("boards_retrieve", board)
        value("boards_cards_retrieve", BoardCardsResponse("b", columns, mapOf("todo" to listOf(card))))
        value("tasks_retrieve", card)
        value("tasks_checklist_list", emptyList<Any>())
        value("tasks_comments_list", emptyList<Any>())
    }

    private var viewer = "me"
    private lateinit var cache: ManagedStapelCache

    /** Presenters live here; another store is a process the system ended and started again. */
    private var store by mutableStateOf(ViewModelStore())

    private fun ComposeUiTest.show(content: @Composable ScreenScope.(StapelTasks) -> Unit) = setContent {
        val app = rememberCoroutineScope()
        val tasks = remember {
            cache = StapelCache(StapelCacheConfig(json = WireJson, scope = app, clock = Clock.System))
            app.launch { cache.setAccount("me") }
            StapelTasks(TasksApiClient(transport), cache, TasksConfig(viewer = { viewer }, permission = MutableStateFlow(TasksPermission.Manage), cardsPollEvery = null), app)
        }
        val owner = remember(store) { val current = store; object : ViewModelStoreOwner { override val viewModelStore = current } }
        val strings = remember { StapelStrings { register(CoreUiBundle); register(TasksUiBundle) } }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner, LocalStapelAnalytics provides analytics) {
            StapelTheme(
                skin = FoundationSkin, mode = ThemeMode.Light, strings = strings,
                layout = stapelLayout(StapelDefaultTokens, 390.dp, input = StapelInput.Touch, platformTouchFloor = 44.dp),
            ) { Box(Modifier.size(390.dp, 780.dp)) { scope.content(tasks) } }
        }
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theAddressOpensItsCardOnce() = runComposeUiTest {
        var route by mutableStateOf(BoardRoute("b", "1"))
        show { Board(it, route, callbacks) }
        awaitUntil { exists(TasksTestTags.TASK) }
        onNodeWithTag(TasksTestTags.TASK_CLOSE).performClick()
        awaitUntil { !exists(TasksTestTags.TASK) && exists(TasksTestTags.card("1")) }
        assertEquals(listOf("open b 1", "open b null"), told)
        route = BoardRoute("b")
        waitForIdle()
        assertEquals(2, told.size)
    }

    @Test
    fun theOpenCardOutlivesItsPresenterAndAClosedOneStaysClosed() = runComposeUiTest {
        var route by mutableStateOf(BoardRoute("b"))
        show { Board(it, route, callbacks) }
        awaitUntil { exists(TasksTestTags.card("1")) }
        onNodeWithTag(TasksTestTags.card("1")).performClick()
        awaitUntil { exists(TasksTestTags.TASK) && told.isNotEmpty() }
        store = ViewModelStore()
        awaitUntil { exists(TasksTestTags.TASK) }
        assertEquals(listOf("open b 1"), told, "the app is not told what it knows")
        onNodeWithTag(TasksTestTags.TASK_CLOSE).performClick()
        awaitUntil { told.size == 2 }

        // The card of the address: opened again with its presenter, but not once it was closed.
        route = BoardRoute("b", "1")
        awaitUntil { exists(TasksTestTags.TASK) && told.size == 3 }
        store = ViewModelStore()
        awaitUntil { exists(TasksTestTags.TASK) }
        onNodeWithTag(TasksTestTags.TASK_CLOSE).performClick()
        awaitUntil { told.size == 4 }
        store = ViewModelStore()
        awaitUntil { exists(TasksTestTags.card("1")) }
        assertFalse(exists(TasksTestTags.TASK))
        assertEquals(listOf("open b 1", "open b null", "open b 1", "open b null"), told)
    }

    @Test
    fun aTextTypedByOneAccountIsNotSavedByTheNext() = runComposeUiTest {
        show { Board(it, BoardRoute("b", "1"), callbacks) }
        awaitUntil { exists(TasksTestTags.field(TaskField.Title)) }
        onNodeWithTag(TasksTestTags.field(TaskField.Title)).performTextReplacement("Mine")
        waitForIdle()
        // Everything between two frames: the next account's card is there before the old sheet has left.
        mainClock.autoAdvance = false
        viewer = "other"
        cache.setAccount("other")
        repeat(20) { turnMainLoop(); kotlinx.coroutines.delay(10) }
        mainClock.autoAdvance = true
        awaitUntil { exists(TasksTestTags.card("1")) }
        waitForIdle()
        assertEquals(emptyList(), transport.calls.filter { it.first == "tasks_api_v1_tasks_partial_update" })
    }

    @Test
    fun aRefusedCardIsReportedAndTheBoardStays() = runComposeUiTest {
        transport.on("tasks_api_v1_tasks_retrieve") {
            FakeAnswer.Refusal(ErrorEnvelope(ErrorCode("error.404.tasks_task_not_found"), 404, ErrorParams(emptyMap())))
        }
        show { Board(it, BoardRoute("b", "1"), callbacks) }
        awaitUntil { "refused NotFound" in told }
        awaitUntil { !exists(TasksTestTags.TASK) && exists(TasksTestTags.card("1")) }
        assertEquals(listOf("open b 1", "open b null", "refused NotFound"), told)
    }

    @Test
    fun theListOpensABoardAndReportsACreatedOne() = runComposeUiTest {
        transport.on("tasks_api_v1_boards_create") { FakeAnswer.Value(board.copy(id = "new")) }
        show { Boards(it, callbacks) }
        awaitUntil { exists(TasksTestTags.board("b")) }
        onNodeWithTag(TasksTestTags.board("b")).performClick()
        waitForIdle()
        assertEquals(listOf<Route>(BoardRoute("b")), moves.went)
        onNodeWithTag(TasksTestTags.BOARDS_CREATE).performClick()
        onNodeWithTag(TasksTestTags.CREATE_NAME).performTextInput("Next")
        onNodeWithContentDescription("Column name").performTextInput("Ideas")
        waitForIdle()
        onNodeWithTag(TasksTestTags.CREATE_SUBMIT).performClick()
        awaitUntil { told.isNotEmpty() }
        assertEquals(listOf("created new"), told)
        assertTrue(tracked.any { "created" in it }, "$tracked")
        awaitUntil { !exists(TasksTestTags.CREATE_SUBMIT) }
    }
}
