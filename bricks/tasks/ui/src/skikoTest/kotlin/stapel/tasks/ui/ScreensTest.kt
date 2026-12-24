package stapel.tasks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.ServerRefusal
import stapel.result.TransportFailure
import stapel.result.text.ErrorTextResolver
import stapel.runtime.Analytics
import stapel.runtime.Untracked
import stapel.tasks.TasksPermission
import stapel.tasks.api.model.BoardPresetResponse
import stapel.tasks.api.model.BoardResponse
import stapel.tasks.api.model.ChecklistItemResponse
import stapel.tasks.api.model.ColumnResponse
import stapel.tasks.api.model.PresetColumnResponse
import stapel.tasks.api.model.TaskResponse
import stapel.tasks.board.ChecklistState
import stapel.tasks.board.ColumnDraft
import stapel.tasks.error.TasksError
import stapel.tasks.presentation.BoardIntent
import stapel.tasks.presentation.BoardState
import stapel.tasks.presentation.BoardsIntent
import stapel.tasks.presentation.BoardsState
import stapel.tasks.presentation.CardMove
import stapel.tasks.presentation.MoveOutcome
import stapel.tasks.presentation.TaskField
import stapel.tasks.presentation.TaskIntent
import stapel.tasks.presentation.TaskState
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelErrorText
import stapel.ui.LocalStapelKeySource
import stapel.ui.StapelButton
import stapel.ui.StapelInput
import stapel.ui.StapelKeySource
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.material3.StapelMaterialTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The default screens under both skins and locales, on a phone and wide: what they draw and ask for. */
@OptIn(ExperimentalTestApi::class)
class ScreensTest {
    private class Recorder : Analytics {
        val tracked = mutableListOf<Pair<String, Map<String, String>>>()
        override fun track(event: String, props: Map<String, String>) {
            tracked += event to props
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}
    }

    private val recorder = Recorder()
    private var material by mutableStateOf(false)
    private var locale by mutableStateOf("en")
    private var fontScale by mutableStateOf(1f)
    private var width by mutableStateOf(360.dp)
    private var slots by mutableStateOf(TasksSlots.None)
    private val clock = TasksClock(Instant.parse("2026-01-10T12:00:00Z"), TimeZone.UTC)

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        key(material, locale, width) {
            val strings = remember { StapelStrings { initialLocale = locale; register(CoreUiBundle); register(TasksUiBundle) } }
            val layout = stapelLayout(StapelDefaultTokens, width, input = StapelInput.Touch, platformTouchFloor = 48.dp)
            CompositionLocalProvider(
                LocalStapelErrorText provides ErrorTextResolver(tasksErrorCatalogs()),
                LocalDensity provides Density(1f, fontScale),
                LocalStapelAnalytics provides recorder,
                LocalTasksClock provides clock,
                LocalTasksSlots provides slots,
            ) {
                val body: @Composable () -> Unit = { Box(Modifier.size(width, 740.dp)) { content() } }
                if (material) StapelMaterialTheme(mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
                else StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
            }
        }
    }

    private fun ComposeUiTest.eachVariant(widths: List<Dp> = listOf(360.dp), block: (String) -> Unit) {
        for (w in widths) for (m in listOf(false, true)) for (l in listOf("en", "ru")) for (scale in listOf(1f, 2f)) {
            width = w
            material = m
            locale = l
            fontScale = scale
            waitForIdle()
            block("$w material=$m $l x$scale")
        }
        width = 360.dp
        material = false
        locale = "en"
        fontScale = 1f
        waitForIdle()
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The skins announce the error of a field as its semantics error, not as a text node. */
    private fun ComposeUiTest.refuses(text: String) =
        onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Error, text)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    private fun refusal(code: String, status: Int) = TasksError.of(ServerRefusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(emptyMap()))))

    private val offline = TasksError.of(TransportFailure.Offline("test"))

    private fun column(key: String, order: Int, category: String, limit: Int? = null, nameKey: String = "tasks.column.$key") =
        ColumnResponse(id = key, boardId = "b", key = key, name = key, nameKey = nameKey, order = order, category = category, wipLimit = limit)

    private val columns = listOf(column("todo", 0, "backlog", limit = 1), column("in_progress", 1, "active"), column("own", 2, "done", nameKey = ""))

    private fun card(id: String, column: String = "todo", title: String = "Card $id") = TaskResponse(
        id = id, boardId = "b", column = column, category = "active", position = id, title = title, description = "", creatorId = null,
    )

    private val board = BoardResponse(id = "b", workspaceId = null, name = "Release", slug = "release", columns = columns)

    private fun boardState(permission: TasksPermission = TasksPermission.Manage) = BoardState(
        "b", permission = permission, board = board, columns = columns, loaded = true,
        cards = mapOf("todo" to listOf(card("1"), card("2")), "in_progress" to listOf(card("3", "in_progress")), "own" to emptyList()),
    )

    // ---- the list

    @Test
    fun theListOpensABoardAndOnlyAManagerSeesCreateAndArchive() = runComposeUiTest {
        var state by mutableStateOf(BoardsState(permission = TasksPermission.Manage, boards = listOf(board), loading = false))
        val opened = mutableListOf<String>()
        val intents = mutableListOf<BoardsIntent>()
        show { BoardsScreen(state, { intents += it }, { opened += it }) }
        eachVariant { variant ->
            assertTrue(shows("Release"), variant)
            assertTrue(exists(TasksTestTags.BOARDS_CREATE) && exists(TasksTestTags.boardArchive("b")), variant)
        }
        tap(TasksTestTags.board("b"))
        assertEquals(listOf("b"), opened)
        tap(TasksTestTags.boardArchive("b"))
        assertTrue(shows("Archive this board?"))
        assertEquals(emptyList(), intents, "asked first")
        for (permission in listOf(TasksPermission.View, TasksPermission.Edit)) {
            state = state.copy(permission = permission)
            waitForIdle()
            assertFalse(exists(TasksTestTags.BOARDS_CREATE) || exists(TasksTestTags.boardArchive("b")), "$permission")
            assertFalse(shows("Archive this board?"), "$permission: an open question goes away")
        }
        state = state.copy(boards = emptyList())
        waitForIdle()
        assertTrue(shows("No boards yet"))
        assertFalse(exists(TasksTestTags.BOARDS_CREATE))
    }

    @Test
    fun aBoardIsCreatedFromAPresetAndTheFormCloses() = runComposeUiTest {
        val presets = listOf(BoardPresetResponse("simple", listOf(PresetColumnResponse("todo", "To do", "backlog", "tasks.column.todo"))))
        var state by mutableStateOf(BoardsState(permission = TasksPermission.Manage, loading = false, presets = presets))
        val intents = mutableListOf<BoardsIntent>()
        show { BoardsScreen(state, { intents += it }, {}) }
        tap(TasksTestTags.BOARDS_CREATE)
        onNodeWithTag(TasksTestTags.CREATE_SUBMIT).assertIsNotEnabled()
        onNodeWithTag(TasksTestTags.CREATE_NAME).performTextInput("Next")
        waitForIdle()
        tap(TasksTestTags.CREATE_SUBMIT)
        assertEquals(listOf(BoardsIntent.CreateFormOpened, BoardsIntent.Create("Next", "simple")), intents)
        state = state.copy(createError = refusal("error.503.tasks_scope_unresolved", 503))
        waitForIdle()
        assertTrue(shows("Pick a workspace and try again"))
        state = state.copy(createError = null, created = 1, boards = listOf(board))
        waitForIdle()
        assertFalse(exists(TasksTestTags.CREATE_SUBMIT))
    }

    @Test
    fun withoutPresetsABoardStillGetsItsOwnColumns() = runComposeUiTest {
        val intents = mutableListOf<BoardsIntent>()
        show { BoardsScreen(BoardsState(permission = TasksPermission.Manage, loading = false, presetsError = offline), { intents += it }, {}) }
        tap(TasksTestTags.BOARDS_CREATE)
        onNodeWithTag(TasksTestTags.CREATE_NAME).performTextInput("Next")
        waitForIdle()
        onNodeWithTag(TasksTestTags.CREATE_SUBMIT).assertIsNotEnabled()
        onNodeWithContentDescription("Column name").performTextInput("Review")
        waitForIdle()
        tap(TasksTestTags.CREATE_SUBMIT)
        assertEquals(BoardsIntent.Create("Next", null, listOf(ColumnDraft("Review"))), intents.last())
    }

    @Test
    fun aFormOrAQuestionOfOneWorkspaceOrAccountIsNotAnsweredInAnother() = runComposeUiTest {
        val here = BoardsState("ws-a", "me", TasksPermission.Manage, boards = listOf(board), loading = false, presetsError = offline)
        for (elsewhere in listOf(here.copy(workspace = "ws-b"), here.copy(viewer = "other"))) {
            var state by mutableStateOf(here)
            val intents = mutableListOf<BoardsIntent>()
            page = { BoardsScreen(state, { intents += it }, {}) }
            if (!started) show { page() }
            started = true
            waitForIdle()
            tap(TasksTestTags.BOARDS_CREATE)
            onNodeWithTag(TasksTestTags.CREATE_NAME).performTextInput("Theirs")
            onNodeWithTag(TasksTestTags.createColumnName(0)).performTextInput("Secret")
            waitForIdle()
            state = elsewhere
            waitForIdle()
            assertFalse(exists(TasksTestTags.CREATE_SUBMIT), "the form is closed")
            tap(TasksTestTags.BOARDS_CREATE)
            assertFalse(shows("Theirs") || shows("Secret"), "a new form is empty")
            onNodeWithTag(TasksTestTags.CREATE_SUBMIT).assertIsNotEnabled()

            state = here
            waitForIdle()
            assertFalse(exists(TasksTestTags.CREATE_SUBMIT))
            tap(TasksTestTags.boardArchive("b"))
            assertTrue(shows("Archive this board?"))
            state = elsewhere
            waitForIdle()
            assertFalse(shows("Archive this board?"), "the question is taken back")
            assertEquals(emptyList(), intents.filter { it is BoardsIntent.Create || it is BoardsIntent.Archive })
        }
    }

    private var page: @Composable () -> Unit by mutableStateOf({})
    private var started = false

    @Test
    fun aTypedCardTitleStaysWithItsWorkspaceAndAccount() = runComposeUiTest {
        val here = boardState().copy(workspace = "ws-a", viewer = "me")
        var state by mutableStateOf(here)
        show { BoardScreen(state, {}, {}, {}) }
        for (elsewhere in listOf(here.copy(workspace = "ws-b"), here.copy(viewer = "other"))) for (w in listOf(360.dp, 1200.dp)) {
            width = w
            state = here
            waitForIdle()
            onNodeWithTag(TasksTestTags.newCard("todo")).performTextInput("Secret")
            waitForIdle()
            assertTrue(shows("Secret"))
            state = elsewhere
            waitForIdle()
            assertFalse(shows("Secret"), "$w")
        }
    }

    @Test
    fun everyControlOfTheFormsCarriesItsTag() = runComposeUiTest {
        val filtered = boardState().copy(cards = mapOf("todo" to listOf(card("1").copy(assigneeIds = listOf("u1")))))
        page = { BoardScreen(filtered, {}, {}, {}) }
        show { page() }
        width = 1200.dp
        waitForIdle()
        assertTrue(exists(TasksTestTags.FILTER_CATEGORY) && exists(TasksTestTags.FILTER_ASSIGNEE))
        tap(TasksTestTags.MANAGE_COLUMNS)
        assertTrue(columns.all { exists(TasksTestTags.columnDown(it.key)) })
        assertTrue(exists(TasksTestTags.COLUMN_CATEGORY) && exists(TasksTestTags.COLUMN_LIMIT))
        page = { BoardsScreen(BoardsState(permission = TasksPermission.Manage, loading = false, presetsError = offline), {}, {}) }
        waitForIdle()
        tap(TasksTestTags.BOARDS_CREATE)
        onNodeWithTag(TasksTestTags.CREATE_COLUMN_ADD).performScrollTo()
        tap(TasksTestTags.CREATE_COLUMN_ADD)
        for (n in 0..1) {
            val tags = listOf(TasksTestTags.createColumnName(n), TasksTestTags.createColumnCategory(n), TasksTestTags.createColumnLimit(n), TasksTestTags.createColumnRemove(n))
            assertTrue(tags.all { exists(it) }, "$n")
        }
        onNodeWithTag(TasksTestTags.createColumnRemove(0)).performScrollTo()
        tap(TasksTestTags.createColumnRemove(0))
        assertFalse(exists(TasksTestTags.createColumnName(0)))
        val saved = mutableListOf<TaskIntent>()
        page = { TaskSheet(taskState(task = card("1").copy(dueAt = Instant.parse("2026-02-01T00:00:00Z"))), place, { saved += it }, { _, _ -> }, {}) }
        waitForIdle()
        onNodeWithTag(TasksTestTags.field(TaskField.Title)).performTextReplacement("Better")
        waitForIdle()
        onNodeWithTag(TasksTestTags.fieldSave(TaskField.Title)).performScrollTo()
        tap(TasksTestTags.fieldSave(TaskField.Title))
        assertTrue(TaskIntent.SaveTitle("Better") in saved)
        onNodeWithTag(TasksTestTags.TASK_DUE_CLEAR).performScrollTo()
        tap(TasksTestTags.TASK_DUE_CLEAR)
        assertTrue(TaskIntent.SetDue(null) in saved)
    }

    // ---- the board

    @Test
    fun aPhoneShowsOneColumnAtATimeAndAWideScreenAll() = runComposeUiTest {
        show { BoardScreen(boardState(), {}, {}, {}) }
        eachVariant { variant ->
            assertTrue(exists(TasksTestTags.COLUMN_SWITCHER) && exists(TasksTestTags.column("todo")), variant)
            assertFalse(exists(TasksTestTags.column("in_progress")), variant)
            assertTrue(shows(if (locale == "ru") "К выполнению (2)" else "To do (2)"), variant)
        }
        onNode(hasText("In progress (1)", substring = true)).performClick()
        waitForIdle()
        assertTrue(exists(TasksTestTags.card("3")) && !exists(TasksTestTags.card("1")))
        eachVariant(listOf(1200.dp)) { variant ->
            assertFalse(exists(TasksTestTags.COLUMN_SWITCHER), variant)
            assertTrue(columns.all { exists(TasksTestTags.column(it.key)) }, variant)
        }
    }

    @Test
    fun aColumnSaysWhenItIsOverItsLimit() = runComposeUiTest {
        show { BoardScreen(boardState(), {}, {}, {}) }
        eachVariant { assertTrue(shows(if (locale == "ru") "Превышен лимит WIP: 1" else "Over the WIP limit of 1"), it) }
    }

    @Test
    fun aCardIsOpenedAndDrawnByTheHostOfTheSheet() = runComposeUiTest {
        var state by mutableStateOf(boardState())
        show { BoardScreen(state, { if (it is BoardIntent.OpenTask) state = state.copy(openTaskId = it.taskId) }, {}, { StapelText("sheet $it") }) }
        tap(TasksTestTags.card("2"))
        assertTrue(shows("sheet 2"))
    }

    @Test
    fun aViewerHasNoControlsThatChangeAndAnEditorNoneForColumns() = runComposeUiTest {
        var state by mutableStateOf(boardState(TasksPermission.View))
        show { BoardScreen(state, {}, {}, {}) }
        for (w in listOf(360.dp, 1200.dp)) {
            width = w
            state = boardState(TasksPermission.View)
            waitForIdle()
            assertTrue(exists(TasksTestTags.card("1")))
            assertFalse(exists(TasksTestTags.newCard("todo")) || exists(TasksTestTags.MANAGE_COLUMNS), "view $w")
            state = boardState(TasksPermission.Edit)
            waitForIdle()
            assertFalse(exists(TasksTestTags.MANAGE_COLUMNS), "edit $w")
        }
        assertTrue(exists(TasksTestTags.newCard("todo")))
    }

    @Test
    fun anEmptyTitleIsRefusedInPlaceAndASavedOneClears() = runComposeUiTest {
        var state by mutableStateOf(boardState())
        val intents = mutableListOf<BoardIntent>()
        show { BoardScreen(state, { intents += it }, {}, {}) }
        width = 1200.dp
        waitForIdle()
        assertFalse(refuses("Give the card a title first."))
        tap(TasksTestTags.newCardSubmit("todo"))
        assertTrue(refuses("Give the card a title first."))
        onNodeWithTag(TasksTestTags.newCard("todo")).performTextInput("New card")
        waitForIdle()
        assertFalse(refuses("Give the card a title first."))
        tap(TasksTestTags.newCardSubmit("todo"))
        assertEquals(listOf<BoardIntent>(BoardIntent.CreateTask("todo", "New card")), intents.filterIsInstance<BoardIntent.CreateTask>())
        state = state.copy(createErrors = mapOf("todo" to offline))
        waitForIdle()
        assertTrue(shows("New card"), "a failure keeps the text")
        state = state.copy(createErrors = emptyMap(), created = mapOf("todo" to 1))
        waitForIdle()
        assertFalse(shows("New card"))
    }

    @Test
    fun everyEndOfAMoveIsSaidInWords() = runComposeUiTest {
        var move by mutableStateOf(CardMove("1", "todo", "own"))
        val intents = mutableListOf<BoardIntent>()
        show { BoardScreen(boardState().copy(move = move, deferred = setOf("1")), { intents += it }, {}, {}) }
        assertFalse(exists(TasksTestTags.MOVE_STATUS), "nothing while it is under way")
        for ((outcome, text) in listOf(
            MoveOutcome.Applied to "Moved to own.", MoveOutcome.Deferred to "waiting for approval", MoveOutcome.Denied to "does not allow that move",
            MoveOutcome.Failed to "back where it was",
        )) {
            move = move.copy(outcome = outcome)
            waitForIdle()
            assertTrue(shows(text), "$outcome")
        }
        move = move.copy(outcome = MoveOutcome.Denied, reasonKey = "tasks.unknown.reason")
        waitForIdle()
        assertTrue(shows("does not allow that move") && !shows("tasks.unknown.reason"), "a key without a text is never shown")
        assertTrue(shows("Pending approval"))
    }

    @Test
    fun aStaleBoardKeepsItsCardsAndARefusedOneHasNone() = runComposeUiTest {
        var state by mutableStateOf(boardState().copy(staleError = offline))
        val intents = mutableListOf<BoardIntent>()
        show { BoardScreen(state, { intents += it }, {}, {}) }
        eachVariant { assertTrue(exists(TasksTestTags.STALE), it) }
        assertTrue(exists(TasksTestTags.card("1")))
        onNodeWithText("Refresh").performClick()
        waitForIdle()
        assertEquals(listOf<BoardIntent>(BoardIntent.Refresh), intents)
        assertEquals(listOf("tasks.load.retried" to mapOf("screen" to "board", "via" to "stale")), recorder.tracked.toList())
        state = BoardState("b", permission = TasksPermission.Manage, error = refusal("error.403.tasks_forbidden", 403))
        eachVariant(listOf(360.dp, 1200.dp)) { variant ->
            assertTrue(exists(TasksTestTags.ERROR), variant)
            assertFalse(exists(TasksTestTags.card("1")) || exists(TasksTestTags.MANAGE_COLUMNS), variant)
        }
    }

    @Test
    fun theAppMayDrawAFailureOrLeaveItToTheLibrary() = runComposeUiTest {
        slots = TasksSlots(failure = { failure -> if (!failure.stale) StapelText("app: ${failure.error.reason}"); !failure.stale })
        var state by mutableStateOf(BoardState("b", error = refusal("error.404.tasks_board_not_found", 404)))
        show { BoardScreen(state, {}, {}, {}) }
        assertTrue(shows("app: NotFound"))
        assertFalse(exists(TasksTestTags.ERROR))
        state = boardState().copy(staleError = offline)
        waitForIdle()
        assertTrue(exists(TasksTestTags.STALE))
    }

    @Test
    fun columnsAreReorderedOnSaveAndADuplicateKeyIsExplained() = runComposeUiTest {
        var state by mutableStateOf(boardState())
        val intents = mutableListOf<BoardIntent>()
        show { BoardScreen(state, { intents += it }, {}, {}) }
        tap(TasksTestTags.MANAGE_COLUMNS)
        onNodeWithTag(TasksTestTags.COLUMNS_SAVE).assertIsNotEnabled()
        tap(TasksTestTags.columnUp("own"))
        tap(TasksTestTags.COLUMNS_SAVE)
        assertEquals(listOf(BoardIntent.ColumnsOpened, BoardIntent.ReorderColumns(listOf("todo", "own", "in_progress"))), intents)
        onNodeWithTag(TasksTestTags.COLUMN_ADD).performScrollTo().assertIsNotEnabled()
        onNodeWithTag(TasksTestTags.COLUMN_NAME).performTextInput("Own")
        waitForIdle()
        onNodeWithTag(TasksTestTags.COLUMN_ADD).performScrollTo()
        tap(TasksTestTags.COLUMN_ADD)
        assertEquals(BoardIntent.AddColumn(ColumnDraft("Own")), intents.last())
        state = state.copy(addColumnError = refusal("error.409.tasks_column_exists", 409))
        waitForIdle()
        assertTrue(shows("Pick a key this board does not already use."))
    }

    // ---- the card

    private val step = ChecklistItemResponse("s1", "Write it", "pending", 0)

    private fun taskState(permission: TasksPermission = TasksPermission.Edit, task: TaskResponse = card("1")) = TaskState(
        "1", permission = permission, task = task, checklist = listOf(step), checklistLoading = false, commentsLoading = false,
    )

    private val place = TaskPlace(columns, "todo", index = 0, count = 2, canMove = true, canReorder = true)

    @Test
    fun theCardIsMovedFromItsSheet() = runComposeUiTest {
        val moves = mutableListOf<Pair<String, Int?>>()
        show { TaskSheet(taskState(), place, {}, { to, at -> moves += to to at }, {}) }
        eachVariant(listOf(360.dp, 1200.dp)) { variant ->
            assertTrue(exists(TasksTestTags.TASK_COLUMN) && exists(TasksTestTags.TASK), variant)
            onNodeWithTag(TasksTestTags.TASK_MOVE_UP).assertIsNotEnabled()
        }
        onNodeWithTag(TasksTestTags.TASK_MOVE_DOWN).performScrollTo()
        tap(TasksTestTags.TASK_MOVE_DOWN)
        tap(TasksTestTags.TASK_COLUMN)
        onNodeWithText("In progress").performClick()
        waitForIdle()
        assertEquals(listOf<Pair<String, Int?>>("todo" to 1, "in_progress" to null), moves)
    }

    @Test
    fun whatWasTypedIsSavedByTheButtonAndOnClosing() = runComposeUiTest {
        var open by mutableStateOf(true)
        val intents = mutableListOf<TaskIntent>()
        show { if (open) TaskSheet(taskState(), place, { intents += it }, { _, _ -> }, {}) }
        onNodeWithTag(TasksTestTags.field(TaskField.Title)).performTextReplacement("Better")
        waitForIdle()
        onNodeWithText("Save").performClick()
        waitForIdle()
        assertTrue(TaskIntent.SaveTitle("Better") in intents)
        intents.clear()
        onNodeWithTag(TasksTestTags.field(TaskField.Title)).performTextReplacement("")
        onNodeWithTag(TasksTestTags.field(TaskField.Description)).performScrollTo().performTextInput("Why")
        waitForIdle()
        open = false
        waitForIdle()
        assertEquals(listOf<TaskIntent>(TaskIntent.SaveDescription("Why")), intents.distinct(), "an empty title is not saved")
    }

    @Test
    fun aDateIsSavedWhenItIsOne() = runComposeUiTest {
        val intents = mutableListOf<TaskIntent>()
        show { TaskSheet(taskState(), place, { intents += it }, { _, _ -> }, {}) }
        val due = onNodeWithTag(TasksTestTags.field(TaskField.Due))
        due.performScrollTo().performTextInput("2026-13-01")
        onNodeWithTag(TasksTestTags.STEP_TEXT).performScrollTo().performClick()
        waitForIdle()
        assertTrue(refuses("Enter the date as YYYY-MM-DD."))
        assertEquals(emptyList(), intents)
        // Two taps on one field in a row are a double tap, which iOS takes for a selection.
        mainClock.advanceTimeBy(1_000)
        due.performScrollTo().performTextReplacement("2026-02-01")
        onNodeWithTag(TasksTestTags.STEP_TEXT).performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf<TaskIntent>(TaskIntent.SetDue(Instant.parse("2026-02-01T00:00:00Z"))), intents.toList())
    }

    @Test
    fun enterSendsACommentAndAStepIsTicked() = runComposeUiTest {
        val intents = mutableListOf<TaskIntent>()
        // The web cannot tell a hardware key, so the test states it.
        show {
            CompositionLocalProvider(LocalStapelKeySource provides StapelKeySource { true }) { TaskSheet(taskState(), place, { intents += it }, { _, _ -> }, {}) }
        }
        onNodeWithTag(TasksTestTags.step("s1")).performScrollTo()
        tap(TasksTestTags.step("s1"))
        val comment = onNodeWithTag(TasksTestTags.COMMENT_TEXT)
        comment.performScrollTo().performTextInput("Done?")
        waitForIdle()
        comment.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(TaskIntent.SetStep("s1", ChecklistState.Done), TaskIntent.Comment("Done?")), intents.toList())
    }

    @Test
    fun aCardThatCannotBeChangedSaysWhyAndHasNoControls() = runComposeUiTest {
        var state by mutableStateOf(taskState())
        val intents = mutableListOf<TaskIntent>()
        val moves = mutableListOf<String>()
        show { TaskSheet(state, place, { intents += it }, { to, _ -> moves += to }, {}) }
        for ((text, readOnly) in listOf(
            "can only be read" to taskState(TasksPermission.Manage, card("1").copy(isArchived = true)),
            "You can read this card" to taskState(TasksPermission.View),
        )) {
            state = readOnly
            waitForIdle()
            assertTrue(shows(text))
            assertFalse(exists(TasksTestTags.TASK_ARCHIVE) || exists(TasksTestTags.COMMENT_TEXT) || exists(TasksTestTags.STEP_TEXT) || exists(TasksTestTags.TASK_MOVE_DOWN), text)
            onNodeWithTag(TasksTestTags.TASK_COLUMN).assertIsNotEnabled()
            onNodeWithTag(TasksTestTags.field(TaskField.Priority)).assertIsNotEnabled()
            onNodeWithTag(TasksTestTags.step("s1")).assertIsNotEnabled()
        }
        assertEquals(0, intents.size + moves.size)
    }

    @Test
    fun theAppsPickerChoosesPeopleWithoutOneTheyAreOnlyRead() = runComposeUiTest {
        val intents = mutableListOf<TaskIntent>()
        val people = object : TasksPeople {
            @Composable
            override fun name(userId: String) = if (userId == "u1") "Ann" else null
        }
        slots = TasksSlots(people = people)
        show { TaskSheet(taskState(task = card("1").copy(assigneeIds = listOf("u1", "xyz"))), place, { intents += it }, { _, _ -> }, {}) }
        assertTrue(shows("Ann") && shows("XY") && shows("has not wired a people picker"))
        slots = TasksSlots(people = people, assignees = { value, enabled, onChange -> StapelButton("pick ${value.size} $enabled", { onChange(value + "u3") }, event = Untracked("test")) })
        waitForIdle()
        onNodeWithText("pick 2 true").performScrollTo().assertIsEnabled().performClick()
        waitForIdle()
        assertEquals(listOf<TaskIntent>(TaskIntent.Assign(listOf("u1", "xyz", "u3"))), intents.toList())
    }

    @Test
    fun aFieldThatWasNotSavedSaysWhyAndArchivingAsksFirst() = runComposeUiTest {
        val intents = mutableListOf<TaskIntent>()
        show {
            TaskSheet(taskState().copy(fieldErrors = mapOf(TaskField.Priority to offline), saving = setOf(TaskField.Assignees)), place, { intents += it }, { _, _ -> }, {})
        }
        eachVariant { variant ->
            assertTrue(exists(TasksTestTags.fieldError(TaskField.Priority)), variant)
            assertTrue(shows(if (locale == "ru") "Сохраняем…" else "Saving…"), variant)
        }
        onNodeWithTag(TasksTestTags.TASK_ARCHIVE).performScrollTo()
        tap(TasksTestTags.TASK_ARCHIVE)
        assertTrue(shows("Archive this card?"))
        assertEquals(emptyList(), intents)
    }
}
