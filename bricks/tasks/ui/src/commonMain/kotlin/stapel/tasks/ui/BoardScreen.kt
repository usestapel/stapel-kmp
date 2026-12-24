package stapel.tasks.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiStrings
import stapel.runtime.Untracked
import stapel.tasks.api.model.ColumnResponse
import stapel.tasks.api.model.PriorityLevelResponse
import stapel.tasks.api.model.TaskResponse
import stapel.tasks.board.ColumnCategories
import stapel.tasks.board.checklistProgress
import stapel.tasks.presentation.BoardFilter
import stapel.tasks.presentation.BoardIntent
import stapel.tasks.presentation.BoardState
import stapel.tasks.presentation.CardMove
import stapel.tasks.presentation.MoveOutcome
import stapel.ui.EmptyState
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelChip
import stapel.ui.StapelIconIds
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelSelect
import stapel.ui.StapelSizeClass
import stapel.ui.StapelSurface
import stapel.ui.StapelTabs
import stapel.ui.StapelText
import stapel.ui.StapelTextField
import stapel.ui.StapelTheme
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.ChipKind
import stapel.ui.skin.ControlSize
import stapel.ui.skin.IconButtonSpec
import stapel.ui.PaneMeasure
import stapel.ui.skin.PullToRefreshSpec
import stapel.ui.StapelTone
import stapel.ui.skin.SurfaceTone
import stapel.ui.skin.TextFieldKind
import stapel.ui.stapelString

private val ColumnWidth = 300.dp

/**
 * One board: on a phone one column at a time under a switcher, otherwise the columns side by side.
 * A card is moved from its sheet ("Column", up and down); there is no drag.
 */
@Composable
public fun BoardScreen(state: BoardState, onIntent: (BoardIntent) -> Unit, onBack: (() -> Unit)?, task: @Composable (String) -> Unit) {
    // A title typed for one workspace and account is never sent by another.
    key(state.workspace, state.viewer) { Board(state, onIntent, onBack, task) }
}

@Composable
private fun Board(state: BoardState, onIntent: (BoardIntent) -> Unit, onBack: (() -> Unit)?, task: @Composable (String) -> Unit) {
    var managing by rememberSaveable { mutableStateOf(false) }
    val phone = StapelTheme.layout.sizeClass == StapelSizeClass.Phone
    val back = LocalTasksSlots.current.back
    val refresh = { onIntent(BoardIntent.Refresh) }
    val name = state.board?.name ?: stapelString(TasksStrings.NavBoard)
    val manage = {
        onIntent(BoardIntent.ColumnsOpened)
        managing = true
    }
    val opens = Untracked("opens a form")
    Box {
        StapelPage(
            Modifier.testTag(TasksTestTags.BOARD),
            measure = PaneMeasure.Full,
            scrollable = false,
            title = name,
            navigation = onBack?.takeIf { back == null }?.let { IconButtonSpec(StapelIconIds.ArrowBack, stapelString(CoreUiStrings.Back), it, event = Untracked("navigation")) },
            actions = if (state.permission.canManage && state.loaded) {
                listOf(IconButtonSpec(StapelIconIds.Settings, stapelString(TasksStrings.BoardManageColumns), manage, testTag = TasksTestTags.MANAGE_COLUMNS, event = opens))
            } else {
                emptyList()
            },
            refresh = PullToRefreshSpec(
                refreshing = false, onRefresh = refresh, label = stapelString(TasksStrings.BoardStaleRetry),
                event = TasksUiEvents.LoadRetried.with("screen" to "board", "via" to "pull"),
            ),
        ) {
            back?.invoke()
            val error = state.error
            when {
                error != null -> ReadFailed(error, "board", Modifier.padding(vertical = StapelTheme.spacing.s3), refresh)
                phone -> PhoneBoard(state, onIntent, refresh)
                else -> WideBoard(state, onIntent, refresh)
            }
        }
        if (managing && state.permission.canManage && state.loaded) ColumnsDialog(state, onIntent) { managing = false }
        state.openTaskId?.let { task(it) }
    }
}

@Composable
private fun PhoneBoard(state: BoardState, onIntent: (BoardIntent) -> Unit, refresh: () -> Unit) {
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val spacing = StapelTheme.spacing
    val current = state.columns.firstOrNull { it.key == picked } ?: state.columns.firstOrNull()
    val cards = state.visibleCards
    Column(Modifier.fillMaxSize()) {
        if (current != null) {
            StapelTabs(
                state.columns.map { "${columnLabel(it)} (${cards[it.key].orEmpty().size})" }, state.columns.indexOf(current),
                { picked = state.columns.getOrNull(it)?.key }, Modifier.fillMaxWidth(), testTag = TasksTestTags.COLUMN_SWITCHER, scrollable = true,
                event = Untracked("switches the column on screen"),
            )
        }
        LazyColumn(
            Modifier.fillMaxSize().then(if (current != null) Modifier.testTag(TasksTestTags.column(current.key)) else Modifier),
            contentPadding = PaddingValues(vertical = spacing.s3), verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            item("notices") { Notices(state, onIntent, refresh, collapsible = true) }
            if (current != null) {
                item("header") { ColumnHeader(current, state.cards[current.key].orEmpty().size) }
                cards(cards[current.key].orEmpty(), state, onIntent)
                if (state.permission.canEdit) item("new-${current.key}") { NewCard(current, state, onIntent) }
            }
        }
    }
}

@Composable
private fun WideBoard(state: BoardState, onIntent: (BoardIntent) -> Unit, refresh: () -> Unit) {
    val spacing = StapelTheme.spacing
    val cards = state.visibleCards
    Column(Modifier.fillMaxSize().padding(vertical = spacing.s3), verticalArrangement = Arrangement.spacedBy(spacing.s3)) {
        Notices(state, onIntent, refresh, collapsible = false)
        Row(Modifier.weight(1f).fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(spacing.s3)) {
            for (column in state.columns) {
                StapelSurface(Modifier.width(ColumnWidth), tone = SurfaceTone.Sunken, testTag = TasksTestTags.column(column.key)) {
                    Column(Modifier.padding(spacing.s2), verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
                        ColumnHeader(column, state.cards[column.key].orEmpty().size)
                        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
                            cards(cards[column.key].orEmpty(), state, onIntent)
                        }
                        if (state.permission.canEdit) NewCard(column, state, onIntent)
                    }
                }
            }
        }
    }
}

/** Everything over the columns: the filters, what the last move did, and what is wrong with the data shown. */
@Composable
private fun Notices(state: BoardState, onIntent: (BoardIntent) -> Unit, refresh: () -> Unit, collapsible: Boolean) {
    val spacing = StapelTheme.spacing
    Column(verticalArrangement = Arrangement.spacedBy(spacing.s3)) {
        state.staleError?.let { StaleNotice(it, "board", onRetry = refresh) }
        state.move?.let { MoveStatus(it, state.columns) { onIntent(BoardIntent.DismissMove) } }
        if (state.truncated) {
            StapelBanner(
                StapelTone.Warning, stapelString(TasksStrings.BoardTruncated, "count" to state.cards.values.sumOf { it.size }),
                testTag = TasksTestTags.TRUNCATED,
            )
        }
        when {
            // A filter that is being applied keeps its controls.
            state.loading && !state.filter.isActive -> Loading()
            else -> {
                Filters(state, onIntent, collapsible)
                if (state.loading) Loading()
                else if (state.columns.isEmpty()) EmptyState(stapelString(TasksStrings.BoardEmpty))
            }
        }
    }
}

@Composable
internal fun Loading() {
    Box(Modifier.fillMaxWidth().padding(StapelTheme.spacing.s6), contentAlignment = Alignment.Center) { StapelProgress() }
}

@Composable
private fun MoveStatus(move: CardMove, columns: List<ColumnResponse>, onDismiss: () -> Unit) {
    val target = columns.firstOrNull { it.key == move.toColumn }?.let { columnLabel(it) } ?: move.toColumn
    val (tone, message) = when (move.outcome) {
        null -> return
        MoveOutcome.Applied -> StapelTone.Success to stapelString(TasksStrings.MoveApplied, "column" to target)
        MoveOutcome.Deferred -> StapelTone.Warning to stapelString(TasksStrings.MoveDeferred)
        MoveOutcome.Denied -> StapelTone.Error to (translated(move.reasonKey) ?: stapelString(TasksStrings.MoveDenied))
        MoveOutcome.Failed -> StapelTone.Error to stapelString(TasksStrings.MoveFailed)
    }
    StapelBanner(tone, message, detail = move.error?.let { errorMessage(it) }, onDismiss = onDismiss, testTag = TasksTestTags.MOVE_STATUS)
}

@Composable
private fun Filters(state: BoardState, onIntent: (BoardIntent) -> Unit, collapsible: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    val filter = state.filter
    if (collapsible) {
        StapelButton(
            stapelString(TasksStrings.BoardFiltersTitle), { open = !open }, variant = if (filter.isActive) ButtonVariant.Primary else ButtonVariant.Secondary,
            size = ControlSize.Small, leadingIcon = StapelIconIds.Search, testTag = TasksTestTags.FILTERS_TOGGLE, event = Untracked("shows or hides the filters"),
        )
        if (!open) return
    }
    val text = rememberTextFieldState(filter.text)
    val latest by rememberUpdatedState(filter)
    LaunchedEffect(text) { snapshotFlow { text.value }.collect { if (it != latest.text) onIntent(BoardIntent.Filter(latest.copy(text = it))) } }
    // Cleared or replaced from outside the field.
    LaunchedEffect(filter.text) { if (filter.text.isEmpty() && text.text.isNotEmpty()) text.setTextAndPlaceCursorAtEnd("") }

    val any = stapelString(TasksStrings.BoardFiltersAny)
    val narrow = Untracked("narrows what is shown")
    val categories = ColumnCategories.associateWith { categoryLabel(it) }
    val people = (state.cards.values.flatten().flatMap { it.assigneeIds.orEmpty() } + listOfNotNull(filter.server.assigneeId)).distinct().associateWith { personLabel(it) }
    val fields: @Composable (Modifier) -> Unit = { modifier ->
        StapelTextField(
            text, stapelString(TasksStrings.BoardFiltersText), modifier, kind = TextFieldKind.Search, testTag = TasksTestTags.FILTER_TEXT,
        )
        StapelSelect(
            stapelString(TasksStrings.BoardFiltersCategory), listOf("") + categories.keys, filter.server.category.orEmpty(),
            { onIntent(BoardIntent.Filter(filter.copy(server = filter.server.copy(category = it.ifEmpty { null })))) }, { categories[it] ?: any },
            event = narrow, modifier = modifier, testTag = TasksTestTags.FILTER_CATEGORY,
        )
        if (people.isNotEmpty()) {
            StapelSelect(
                stapelString(TasksStrings.BoardFiltersAssignee), listOf("") + people.keys, filter.server.assigneeId.orEmpty(),
                { onIntent(BoardIntent.Filter(filter.copy(server = filter.server.copy(assigneeId = it.ifEmpty { null })))) }, { people[it] ?: any },
                event = narrow, modifier = modifier, testTag = TasksTestTags.FILTER_ASSIGNEE,
            )
        }
        if (filter.isActive) {
            StapelButton(
                stapelString(TasksStrings.BoardFiltersClear), { onIntent(BoardIntent.Filter(BoardFilter())) }, variant = ButtonVariant.Text,
                testTag = TasksTestTags.FILTERS_CLEAR, event = narrow,
            )
        }
    }
    val gap = Arrangement.spacedBy(StapelTheme.spacing.s2)
    if (collapsible) {
        Column(verticalArrangement = gap) { fields(Modifier.fillMaxWidth()) }
    } else {
        Row(horizontalArrangement = gap, verticalAlignment = Alignment.Bottom) { fields(Modifier.width(ColumnWidth * 0.75f)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnHeader(column: ColumnResponse, count: Int) {
    val spacing = StapelTheme.spacing
    FlowRow(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.s2), verticalArrangement = Arrangement.spacedBy(spacing.s1),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        StapelText(columnLabel(column), style = StapelTheme.type.label)
        StapelChip(categoryLabel(column.category), kind = ChipKind.Status, size = ControlSize.Small)
        val limit = column.wipLimit
        when {
            limit == null -> StapelText(count.toString(), style = StapelTheme.type.bodySmall, color = StapelTheme.colors.textMuted)
            count > limit -> StapelChip(
                "${stapelString(TasksStrings.BoardWip, "count" to count, "limit" to limit)} · ${stapelString(TasksStrings.BoardWipExceeded, "limit" to limit)}",
                kind = ChipKind.Status, tone = StapelTone.Warning, size = ControlSize.Small, testTag = TasksTestTags.wip(column.key),
            )
            else -> StapelText(
                stapelString(TasksStrings.BoardWip, "count" to count, "limit" to limit), Modifier.testTag(TasksTestTags.wip(column.key)),
                style = StapelTheme.type.bodySmall, color = StapelTheme.colors.textMuted,
            )
        }
    }
}

private fun LazyListScope.cards(cards: List<TaskResponse>, state: BoardState, onIntent: (BoardIntent) -> Unit) {
    if (cards.isEmpty()) {
        item("empty") { StapelText(stapelString(TasksStrings.BoardEmptyColumn), color = StapelTheme.colors.textMuted) }
    }
    items(cards, key = { it.id }) { card ->
        CardFace(card, state.priorityScale, pending = card.id in state.deferred) { onIntent(BoardIntent.OpenTask(card.id)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardFace(card: TaskResponse, scale: List<PriorityLevelResponse>, pending: Boolean, onOpen: () -> Unit) {
    val spacing = StapelTheme.spacing
    val muted = StapelTheme.colors.textMuted
    val small = StapelTheme.type.bodySmall
    val gap = Arrangement.spacedBy(spacing.s2)
    StapelSurface(
        Modifier.fillMaxWidth(), tone = SurfaceTone.Raised, bordered = true, onClick = onOpen, testTag = TasksTestTags.card(card.id),
        event = Untracked("opens the card; what is done in it is recorded"),
    ) {
        Column(Modifier.fillMaxWidth().padding(spacing.s3), verticalArrangement = gap) {
            StapelText(card.title)
            val progress = checklistProgress(card)
            val due = card.dueAt
            val blocked = card.blockedByIds.orEmpty().size
            if (card.priority != null || due != null || progress != null || blocked > 0 || pending) {
                FlowRow(horizontalArrangement = gap, verticalArrangement = gap, itemVerticalAlignment = Alignment.CenterVertically) {
                    card.priority?.let { StapelChip(priorityLabel(it, scale), kind = ChipKind.Status, size = ControlSize.Small) }
                    due?.let {
                        val day = dayLabel(dueDay(it))
                        if (isOverdue(it, LocalTasksClock.current)) {
                            StapelChip(stapelString(TasksStrings.CardOverdue, "date" to day), kind = ChipKind.Status, tone = StapelTone.Error, size = ControlSize.Small)
                        } else {
                            StapelText(stapelString(TasksStrings.CardDue, "date" to day), style = small, color = muted)
                        }
                    }
                    progress?.let { StapelText(stapelString(TasksStrings.CardChecklist, "done" to it.done, "total" to it.total), style = small, color = muted) }
                    if (blocked > 0) StapelText(stapelString(TasksStrings.CardBlocked, "count" to blocked), style = small, color = muted)
                    if (pending) StapelChip(stapelString(TasksStrings.MovePendingBadge), kind = ChipKind.Status, tone = StapelTone.Warning, size = ControlSize.Small)
                }
            }
            val people = card.assigneeIds.orEmpty()
            if (people.isNotEmpty()) FlowRow(horizontalArrangement = gap, verticalArrangement = gap) { for (id in people) LocalTasksSlots.current.people.Person(id) }
        }
    }
}

@Composable
private fun NewCard(column: ColumnResponse, state: BoardState, onIntent: (BoardIntent) -> Unit) {
    key(column.key) {
        val title = rememberTextFieldState()
        val attempt = rememberAttempt(title)
        val sending = column.key in state.creatingIn
        val send = { attempt.run { onIntent(BoardIntent.CreateTask(column.key, it)) } }
        ClearWhenSaved(title, state.created[column.key] ?: 0)
        Column(verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            StapelTextField(
                title, stapelString(TasksStrings.BoardAddCard), Modifier.fillMaxWidth(), placeholder = stapelString(TasksStrings.BoardAddCardPlaceholder),
                error = if (attempt.refused) stapelString(TasksStrings.GateTitleRequired) else state.createErrors[column.key]?.let { errorMessage(it) },
                readOnly = sending, imeAction = ImeAction.Done, onImeAction = send, testTag = TasksTestTags.newCard(column.key),
            )
            StapelButton(
                stapelString(TasksStrings.BoardAddCardSubmit), send, variant = ButtonVariant.Secondary, loading = sending,
                testTag = TasksTestTags.newCardSubmit(column.key), event = Untracked("the created card is recorded"),
            )
        }
    }
}
