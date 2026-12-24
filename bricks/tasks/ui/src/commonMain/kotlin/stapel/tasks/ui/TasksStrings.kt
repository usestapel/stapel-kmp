package stapel.tasks.ui

import stapel.i18n.I18nBundle
import stapel.i18n.StringKey
import stapel.result.text.ErrorCatalog
import stapel.tasks.api.error.TasksErrorCatalog

/** Typed keys of the copy shared with the web pair (same key names and texts). */
public object TasksStrings {
    /** "Boards". */
    public val NavBoards: StringKey = StringKey("tasks.nav.boards")

    /** "Board". */
    public val NavBoard: StringKey = StringKey("tasks.nav.board")

    /** "Boards". */
    public val BoardsTitle: StringKey = StringKey("tasks.boards.title")

    /** "No boards yet". */
    public val BoardsEmpty: StringKey = StringKey("tasks.boards.empty")

    /** "A board holds the columns your cards move through.". */
    public val BoardsEmptyHint: StringKey = StringKey("tasks.boards.emptyHint")

    /** "New board". */
    public val BoardsCreate: StringKey = StringKey("tasks.boards.create")

    /** "Archive". */
    public val BoardsArchive: StringKey = StringKey("tasks.boards.archive")

    /** "Archive this board?". */
    public val BoardsArchiveQuestion: StringKey = StringKey("tasks.boards.archiveQuestion")

    /** "The board and its cards are kept, but the board leaves this list.". */
    public val BoardsArchiveBody: StringKey = StringKey("tasks.boards.archiveBody")

    /** "{count} columns". */
    public val BoardsColumnCount: StringKey = StringKey("tasks.boards.columnCount")

    /** "Created {date}". */
    public val BoardsCreated: StringKey = StringKey("tasks.boards.created")

    /** "Loading boards…". */
    public val BoardsLoading: StringKey = StringKey("tasks.boards.loading")

    /** "The boards could not be loaded.". */
    public val BoardsFailed: StringKey = StringKey("tasks.boards.failed")

    /** "New board". */
    public val BoardCreateTitle: StringKey = StringKey("tasks.board.create.title")

    /** "Name". */
    public val BoardCreateName: StringKey = StringKey("tasks.board.create.name")

    /** "Release 2.0". */
    public val BoardCreateNamePlaceholder: StringKey = StringKey("tasks.board.create.namePlaceholder")

    /** "Shape". */
    public val BoardCreatePreset: StringKey = StringKey("tasks.board.create.preset")

    /** "Custom columns". */
    public val BoardCreatePresetCustom: StringKey = StringKey("tasks.board.create.presetCustom")

    /** "Columns". */
    public val BoardCreateColumns: StringKey = StringKey("tasks.board.create.columns")

    /** "Add column". */
    public val BoardCreateAddColumn: StringKey = StringKey("tasks.board.create.addColumn")

    /** "Key". */
    public val BoardCreateColumnKey: StringKey = StringKey("tasks.board.create.columnKey")

    /** "Column name". */
    public val BoardCreateColumnName: StringKey = StringKey("tasks.board.create.columnName")

    /** "Category". */
    public val BoardCreateCategory: StringKey = StringKey("tasks.board.create.category")

    /** "WIP limit". */
    public val BoardCreateWipLimit: StringKey = StringKey("tasks.board.create.wipLimit")

    /** "Create board". */
    public val BoardCreateSubmit: StringKey = StringKey("tasks.board.create.submit")

    /** "Remove column {name}". */
    public val BoardCreateRemoveColumn: StringKey = StringKey("tasks.board.create.removeColumn")

    /** "Showing the newest {count} cards. Filter to see the rest.". */
    public val BoardTruncated: StringKey = StringKey("tasks.board.truncated")

    /** "Nothing here". */
    public val BoardEmptyColumn: StringKey = StringKey("tasks.board.emptyColumn")

    /** "This board has no columns yet.". */
    public val BoardEmpty: StringKey = StringKey("tasks.board.empty")

    /** "Add card". */
    public val BoardAddCard: StringKey = StringKey("tasks.board.addCard")

    /** "Card title". */
    public val BoardAddCardPlaceholder: StringKey = StringKey("tasks.board.addCardPlaceholder")

    /** "Add". */
    public val BoardAddCardSubmit: StringKey = StringKey("tasks.board.addCardSubmit")

    /** "{count}/{limit}". */
    public val BoardWip: StringKey = StringKey("tasks.board.wip")

    /** "Over the WIP limit of {limit}". */
    public val BoardWipExceeded: StringKey = StringKey("tasks.board.wipExceeded")

    /** "Manage columns". */
    public val BoardManageColumns: StringKey = StringKey("tasks.board.manageColumns")

    /** "Filters". */
    public val BoardFiltersTitle: StringKey = StringKey("tasks.board.filters.title")

    /** "Assignee". */
    public val BoardFiltersAssignee: StringKey = StringKey("tasks.board.filters.assignee")

    /** "Category". */
    public val BoardFiltersCategory: StringKey = StringKey("tasks.board.filters.category")

    /** "Find in titles". */
    public val BoardFiltersText: StringKey = StringKey("tasks.board.filters.text")

    /** "Clear filters". */
    public val BoardFiltersClear: StringKey = StringKey("tasks.board.filters.clear")

    /** "Any". */
    public val BoardFiltersAny: StringKey = StringKey("tasks.board.filters.any")

    /** "Due {date}". */
    public val CardDue: StringKey = StringKey("tasks.card.due")

    /** "Overdue since {date}". */
    public val CardOverdue: StringKey = StringKey("tasks.card.overdue")

    /** "{done} of {total} steps". */
    public val CardChecklist: StringKey = StringKey("tasks.card.checklist")

    /** "Blocked by {count} cards". */
    public val CardBlocked: StringKey = StringKey("tasks.card.blocked")

    /** "Moved to {column}.". */
    public val MoveApplied: StringKey = StringKey("tasks.move.applied")

    /** "Showing the cards loaded earlier.". */
    public val BoardStale: StringKey = StringKey("tasks.board.stale")

    /** "Refresh". */
    public val BoardStaleRetry: StringKey = StringKey("tasks.board.staleRetry")

    /** "Moved, and waiting for approval.". */
    public val MoveDeferred: StringKey = StringKey("tasks.move.deferred")

    /** "This board does not allow that move.". */
    public val MoveDenied: StringKey = StringKey("tasks.move.denied")

    /** "The move could not be saved. The card is back where it was.". */
    public val MoveFailed: StringKey = StringKey("tasks.move.failed")

    /** "Pending approval". */
    public val MovePendingBadge: StringKey = StringKey("tasks.move.pendingBadge")

    /** "Title". */
    public val TaskTitle: StringKey = StringKey("tasks.task.title")

    /** "Card". */
    public val TaskSheetTitle: StringKey = StringKey("tasks.task.sheetTitle")

    /** "Description". */
    public val TaskDescription: StringKey = StringKey("tasks.task.description")

    /** "What has to happen?". */
    public val TaskDescriptionPlaceholder: StringKey = StringKey("tasks.task.descriptionPlaceholder")

    /** "Column". */
    public val TaskColumn: StringKey = StringKey("tasks.task.column")

    /** "Priority". */
    public val TaskPriority: StringKey = StringKey("tasks.task.priority")

    /** "No priority". */
    public val TaskPriorityNone: StringKey = StringKey("tasks.task.priorityNone")

    /** "Clear due date". */
    public val TaskDueClear: StringKey = StringKey("tasks.task.dueClear")

    /** "Due date". */
    public val TaskDue: StringKey = StringKey("tasks.task.due")

    /** "Assignees". */
    public val TaskAssignees: StringKey = StringKey("tasks.task.assignees")

    /** "This app has not wired a people picker, so assignees can be read but not changed here.". */
    public val TaskAssigneesReadOnly: StringKey = StringKey("tasks.task.assigneesReadOnly")

    /** "Nobody yet". */
    public val TaskAssigneesEmpty: StringKey = StringKey("tasks.task.assigneesEmpty")

    /** "Custom fields". */
    public val TaskFeatures: StringKey = StringKey("tasks.task.features")

    /** "Checklist". */
    public val TaskChecklist: StringKey = StringKey("tasks.task.checklist")

    /** "Comments". */
    public val TaskComments: StringKey = StringKey("tasks.task.comments")

    /** "Created {date}". */
    public val TaskCreated: StringKey = StringKey("tasks.task.created")

    /** "Completed {date}". */
    public val TaskCompleted: StringKey = StringKey("tasks.task.completed")

    /** "This card is archived and can only be read.". */
    public val TaskArchived: StringKey = StringKey("tasks.task.archived")

    /** "Archive card". */
    public val TaskArchive: StringKey = StringKey("tasks.task.archive")

    /** "Archive this card?". */
    public val TaskArchiveQuestion: StringKey = StringKey("tasks.task.archiveQuestion")

    /** "Save". */
    public val TaskSave: StringKey = StringKey("tasks.task.save")

    /** "Saving…". */
    public val TaskSaving: StringKey = StringKey("tasks.task.saving")

    /** "Add step". */
    public val ChecklistAdd: StringKey = StringKey("tasks.checklist.add")

    /** "Next step". */
    public val ChecklistPlaceholder: StringKey = StringKey("tasks.checklist.placeholder")

    /** "No steps yet". */
    public val ChecklistEmpty: StringKey = StringKey("tasks.checklist.empty")

    /** "Mark {text} done". */
    public val ChecklistMarkDone: StringKey = StringKey("tasks.checklist.markDone")

    /** "Mark {text} not done". */
    public val ChecklistMarkPending: StringKey = StringKey("tasks.checklist.markPending")

    /** "Mark {text} failed". */
    public val ChecklistMarkFailed: StringKey = StringKey("tasks.checklist.markFailed")

    /** "Failed". */
    public val ChecklistStateFailed: StringKey = StringKey("tasks.checklist.stateFailed")

    /** "More actions for {text}". */
    public val ChecklistMore: StringKey = StringKey("tasks.checklist.more")

    /** "Write a comment". */
    public val CommentPlaceholder: StringKey = StringKey("tasks.comment.placeholder")

    /** "Send". */
    public val CommentSend: StringKey = StringKey("tasks.comment.send")

    /** "No comments yet". */
    public val CommentEmpty: StringKey = StringKey("tasks.comment.empty")

    /** "Enter — send, Ctrl/⌘/Shift+Enter — new line.". */
    public val CommentHint: StringKey = StringKey("tasks.comment.hint")

    /** "Columns". */
    public val ColumnsTitle: StringKey = StringKey("tasks.columns.title")

    /** "Columns can be reordered and added here. Renaming and removing one is not available.". */
    public val ColumnsNoRename: StringKey = StringKey("tasks.columns.noRename")

    /** "Save order". */
    public val ColumnsSaveOrder: StringKey = StringKey("tasks.columns.saveOrder")

    /** "Pick a key this board does not already use.". */
    public val ColumnsExistsHint: StringKey = StringKey("tasks.columns.existsHint")

    /** "Give the card a title first.". */
    public val GateTitleRequired: StringKey = StringKey("tasks.gate.titleRequired")

    /** "A board needs at least one column.". */
    public val GateColumnsRequired: StringKey = StringKey("tasks.gate.columnsRequired")

    /** "Give the board a name first.". */
    public val GateNameRequired: StringKey = StringKey("tasks.gate.nameRequired")

    /** "Write something first.". */
    public val GateCommentEmpty: StringKey = StringKey("tasks.gate.commentEmpty")

    /** "This deployment could not work out which workspace the board belongs to. Pick a workspace and try again.". */
    public val ScopeUnresolved: StringKey = StringKey("tasks.scope.unresolved")

    /** "Close". */
    public val DialogDismiss: StringKey = StringKey("tasks.dialog.dismiss")
}

/** Typed keys of the copy only this library has. */
public object TasksUiStrings {
    /** "Move up". */
    public val MoveUp: StringKey = StringKey("tasks.ui.move_up")

    /** "Move down". */
    public val MoveDown: StringKey = StringKey("tasks.ui.move_down")

    /** "Move {name} up". */
    public val MoveUpNamed: StringKey = StringKey("tasks.ui.move_up_named")

    /** "Move {name} down". */
    public val MoveDownNamed: StringKey = StringKey("tasks.ui.move_down_named")

    /** "YYYY-MM-DD". */
    public val DueFormat: StringKey = StringKey("tasks.ui.due.format")

    /** "Enter the date as YYYY-MM-DD.". */
    public val DueInvalid: StringKey = StringKey("tasks.ui.due.invalid")

    /** "You can read this card but not change it.". */
    public val ReadOnly: StringKey = StringKey("tasks.ui.task.read_only")

    /** "Showing the card as it was loaded earlier.". */
    public val TaskStale: StringKey = StringKey("tasks.ui.task.stale")

    /** "Describe the step first.". */
    public val StepTextRequired: StringKey = StringKey("tasks.ui.step.text_required")

    /** "Give the column a name first.". */
    public val ColumnNameRequired: StringKey = StringKey("tasks.ui.column.name_required")

    /** "Unknown author". */
    public val UnknownAuthor: StringKey = StringKey("tasks.ui.comment.unknown_author")

    /** "{month} {day}, {year}". */
    public val Date: StringKey = StringKey("tasks.ui.date")

    /** Short month names, January first. */
    public val Months: List<StringKey> = (1..12).map { StringKey("tasks.ui.month.$it") }

    /** Every key of this object: they are not in the web pair's catalogue. */
    public val keys: Set<String> = (Months + listOf(MoveUp, MoveDown, MoveUpNamed, MoveDownNamed, DueFormat, DueInvalid, ReadOnly, TaskStale, StepTextRequired, ColumnNameRequired, UnknownAuthor, Date)).map { it.key }.toSet()
}

private val EN: Map<String, String> = mapOf(
    "tasks.nav.boards" to "Boards",
    "tasks.nav.board" to "Board",
    "tasks.boards.title" to "Boards",
    "tasks.boards.empty" to "No boards yet",
    "tasks.boards.emptyHint" to "A board holds the columns your cards move through.",
    "tasks.boards.create" to "New board",
    "tasks.boards.archive" to "Archive",
    "tasks.boards.archiveQuestion" to "Archive this board?",
    "tasks.boards.archiveBody" to "The board and its cards are kept, but the board leaves this list.",
    "tasks.boards.columnCount" to "{count} columns",
    "tasks.boards.created" to "Created {date}",
    "tasks.boards.loading" to "Loading boards…",
    "tasks.boards.failed" to "The boards could not be loaded.",
    "tasks.board.create.title" to "New board",
    "tasks.board.create.name" to "Name",
    "tasks.board.create.namePlaceholder" to "Release 2.0",
    "tasks.board.create.preset" to "Shape",
    "tasks.board.create.presetCustom" to "Custom columns",
    "tasks.board.create.columns" to "Columns",
    "tasks.board.create.addColumn" to "Add column",
    "tasks.board.create.columnKey" to "Key",
    "tasks.board.create.columnName" to "Column name",
    "tasks.board.create.category" to "Category",
    "tasks.board.create.wipLimit" to "WIP limit",
    "tasks.board.create.submit" to "Create board",
    "tasks.board.create.removeColumn" to "Remove column {name}",
    "tasks.column.todo" to "To do",
    "tasks.column.in_progress" to "In progress",
    "tasks.column.done" to "Done",
    "tasks.category.backlog" to "Backlog",
    "tasks.category.active" to "Active",
    "tasks.category.review" to "Review",
    "tasks.category.waiting" to "Waiting",
    "tasks.category.done" to "Done",
    "tasks.board.truncated" to "Showing the newest {count} cards. Filter to see the rest.",
    "tasks.board.emptyColumn" to "Nothing here",
    "tasks.board.empty" to "This board has no columns yet.",
    "tasks.board.addCard" to "Add card",
    "tasks.board.addCardPlaceholder" to "Card title",
    "tasks.board.addCardSubmit" to "Add",
    "tasks.board.wip" to "{count}/{limit}",
    "tasks.board.wipExceeded" to "Over the WIP limit of {limit}",
    "tasks.board.manageColumns" to "Manage columns",
    "tasks.board.filters.title" to "Filters",
    "tasks.board.filters.assignee" to "Assignee",
    "tasks.board.filters.category" to "Category",
    "tasks.board.filters.text" to "Find in titles",
    "tasks.board.filters.clear" to "Clear filters",
    "tasks.board.filters.any" to "Any",
    "tasks.card.due" to "Due {date}",
    "tasks.card.overdue" to "Overdue since {date}",
    "tasks.card.checklist" to "{done} of {total} steps",
    "tasks.card.blocked" to "Blocked by {count} cards",
    "tasks.move.applied" to "Moved to {column}.",
    "tasks.board.stale" to "Showing the cards loaded earlier.",
    "tasks.board.staleRetry" to "Refresh",
    "tasks.move.deferred" to "Moved, and waiting for approval.",
    "tasks.move.denied" to "This board does not allow that move.",
    "tasks.move.failed" to "The move could not be saved. The card is back where it was.",
    "tasks.move.pendingBadge" to "Pending approval",
    "tasks.task.title" to "Title",
    "tasks.task.sheetTitle" to "Card",
    "tasks.task.description" to "Description",
    "tasks.task.descriptionPlaceholder" to "What has to happen?",
    "tasks.task.column" to "Column",
    "tasks.task.priority" to "Priority",
    "tasks.task.priorityNone" to "No priority",
    "tasks.task.dueClear" to "Clear due date",
    "tasks.task.due" to "Due date",
    "tasks.task.assignees" to "Assignees",
    "tasks.task.assigneesReadOnly" to "This app has not wired a people picker, so assignees can be read but not changed here.",
    "tasks.task.assigneesEmpty" to "Nobody yet",
    "tasks.task.features" to "Custom fields",
    "tasks.task.checklist" to "Checklist",
    "tasks.task.comments" to "Comments",
    "tasks.task.created" to "Created {date}",
    "tasks.task.completed" to "Completed {date}",
    "tasks.task.archived" to "This card is archived and can only be read.",
    "tasks.task.archive" to "Archive card",
    "tasks.task.archiveQuestion" to "Archive this card?",
    "tasks.task.save" to "Save",
    "tasks.task.saving" to "Saving…",
    "tasks.priority.low" to "Low",
    "tasks.priority.normal" to "Normal",
    "tasks.priority.high" to "High",
    "tasks.priority.urgent" to "Urgent",
    "tasks.checklist.add" to "Add step",
    "tasks.checklist.placeholder" to "Next step",
    "tasks.checklist.empty" to "No steps yet",
    "tasks.checklist.markDone" to "Mark {text} done",
    "tasks.checklist.markPending" to "Mark {text} not done",
    "tasks.checklist.markFailed" to "Mark {text} failed",
    "tasks.checklist.stateFailed" to "Failed",
    "tasks.checklist.more" to "More actions for {text}",
    "tasks.comment.placeholder" to "Write a comment",
    "tasks.comment.send" to "Send",
    "tasks.comment.empty" to "No comments yet",
    "tasks.comment.hint" to "Enter — send, Ctrl/⌘/Shift+Enter — new line.",
    "tasks.columns.title" to "Columns",
    "tasks.columns.noRename" to "Columns can be reordered and added here. Renaming and removing one is not available.",
    "tasks.columns.saveOrder" to "Save order",
    "tasks.columns.existsHint" to "Pick a key this board does not already use.",
    "tasks.gate.titleRequired" to "Give the card a title first.",
    "tasks.gate.columnsRequired" to "A board needs at least one column.",
    "tasks.gate.nameRequired" to "Give the board a name first.",
    "tasks.gate.commentEmpty" to "Write something first.",
    "tasks.scope.unresolved" to "This deployment could not work out which workspace the board belongs to. Pick a workspace and try again.",
    "tasks.dialog.dismiss" to "Close",
    "tasks.ui.move_up" to "Move up",
    "tasks.ui.move_down" to "Move down",
    "tasks.ui.move_up_named" to "Move {name} up",
    "tasks.ui.move_down_named" to "Move {name} down",
    "tasks.ui.due.format" to "YYYY-MM-DD",
    "tasks.ui.due.invalid" to "Enter the date as YYYY-MM-DD.",
    "tasks.ui.task.read_only" to "You can read this card but not change it.",
    "tasks.ui.task.stale" to "Showing the card as it was loaded earlier.",
    "tasks.ui.step.text_required" to "Describe the step first.",
    "tasks.ui.column.name_required" to "Give the column a name first.",
    "tasks.ui.comment.unknown_author" to "Unknown author",
    "tasks.ui.date" to "{month} {day}, {year}",
    "tasks.ui.month.1" to "Jan",
    "tasks.ui.month.2" to "Feb",
    "tasks.ui.month.3" to "Mar",
    "tasks.ui.month.4" to "Apr",
    "tasks.ui.month.5" to "May",
    "tasks.ui.month.6" to "Jun",
    "tasks.ui.month.7" to "Jul",
    "tasks.ui.month.8" to "Aug",
    "tasks.ui.month.9" to "Sep",
    "tasks.ui.month.10" to "Oct",
    "tasks.ui.month.11" to "Nov",
    "tasks.ui.month.12" to "Dec",
)

private val RU: Map<String, String> = mapOf(
    "tasks.nav.boards" to "Доски",
    "tasks.nav.board" to "Доска",
    "tasks.boards.title" to "Доски",
    "tasks.boards.empty" to "Досок пока нет",
    "tasks.boards.emptyHint" to "Доска — это колонки, по которым движутся карточки.",
    "tasks.boards.create" to "Новая доска",
    "tasks.boards.archive" to "В архив",
    "tasks.boards.archiveQuestion" to "Отправить доску в архив?",
    "tasks.boards.archiveBody" to "Доска и её карточки сохранятся, но исчезнут из этого списка.",
    "tasks.boards.columnCount" to "Колонок: {count}",
    "tasks.boards.created" to "Создана {date}",
    "tasks.boards.loading" to "Загружаем доски…",
    "tasks.boards.failed" to "Не удалось загрузить доски.",
    "tasks.board.create.title" to "Новая доска",
    "tasks.board.create.name" to "Название",
    "tasks.board.create.namePlaceholder" to "Релиз 2.0",
    "tasks.board.create.preset" to "Форма",
    "tasks.board.create.presetCustom" to "Свои колонки",
    "tasks.board.create.columns" to "Колонки",
    "tasks.board.create.addColumn" to "Добавить колонку",
    "tasks.board.create.columnKey" to "Ключ",
    "tasks.board.create.columnName" to "Название колонки",
    "tasks.board.create.category" to "Категория",
    "tasks.board.create.wipLimit" to "Лимит WIP",
    "tasks.board.create.submit" to "Создать доску",
    "tasks.board.create.removeColumn" to "Удалить колонку {name}",
    "tasks.column.todo" to "К выполнению",
    "tasks.column.in_progress" to "В работе",
    "tasks.column.done" to "Готово",
    "tasks.category.backlog" to "Бэклог",
    "tasks.category.active" to "В работе",
    "tasks.category.review" to "На проверке",
    "tasks.category.waiting" to "Ожидание",
    "tasks.category.done" to "Готово",
    "tasks.board.truncated" to "Показываем последние карточки: {count}. Отфильтруйте, чтобы увидеть остальные.",
    "tasks.board.emptyColumn" to "Пусто",
    "tasks.board.empty" to "На этой доске ещё нет колонок.",
    "tasks.board.addCard" to "Добавить карточку",
    "tasks.board.addCardPlaceholder" to "Название карточки",
    "tasks.board.addCardSubmit" to "Добавить",
    "tasks.board.wip" to "{count}/{limit}",
    "tasks.board.wipExceeded" to "Превышен лимит WIP: {limit}",
    "tasks.board.manageColumns" to "Настроить колонки",
    "tasks.board.filters.title" to "Фильтры",
    "tasks.board.filters.assignee" to "Исполнитель",
    "tasks.board.filters.category" to "Категория",
    "tasks.board.filters.text" to "Поиск по названиям",
    "tasks.board.filters.clear" to "Сбросить фильтры",
    "tasks.board.filters.any" to "Любой",
    "tasks.card.due" to "Срок {date}",
    "tasks.card.overdue" to "Просрочено с {date}",
    "tasks.card.checklist" to "{done} из {total} шагов",
    "tasks.card.blocked" to "Блокируют карточек: {count}",
    "tasks.move.applied" to "Перенесено в «{column}».",
    "tasks.board.stale" to "Показаны карточки, загруженные ранее.",
    "tasks.board.staleRetry" to "Обновить",
    "tasks.move.deferred" to "Перенесено, ожидает подтверждения.",
    "tasks.move.denied" to "Правила доски не разрешают такой перенос.",
    "tasks.move.failed" to "Не удалось сохранить перенос. Карточка вернулась на место.",
    "tasks.move.pendingBadge" to "Ждёт подтверждения",
    "tasks.task.title" to "Название",
    "tasks.task.sheetTitle" to "Карточка",
    "tasks.task.description" to "Описание",
    "tasks.task.descriptionPlaceholder" to "Что нужно сделать?",
    "tasks.task.column" to "Колонка",
    "tasks.task.priority" to "Приоритет",
    "tasks.task.priorityNone" to "Без приоритета",
    "tasks.task.dueClear" to "Убрать срок",
    "tasks.task.due" to "Срок",
    "tasks.task.assignees" to "Исполнители",
    "tasks.task.assigneesReadOnly" to "В этом приложении не подключён выбор людей, поэтому исполнителей здесь можно только прочитать.",
    "tasks.task.assigneesEmpty" to "Пока никого",
    "tasks.task.features" to "Дополнительные поля",
    "tasks.task.checklist" to "Чек-лист",
    "tasks.task.comments" to "Комментарии",
    "tasks.task.created" to "Создана {date}",
    "tasks.task.completed" to "Завершена {date}",
    "tasks.task.archived" to "Карточка в архиве, её можно только читать.",
    "tasks.task.archive" to "В архив",
    "tasks.task.archiveQuestion" to "Отправить карточку в архив?",
    "tasks.task.save" to "Сохранить",
    "tasks.task.saving" to "Сохраняем…",
    "tasks.priority.low" to "Низкий",
    "tasks.priority.normal" to "Обычный",
    "tasks.priority.high" to "Высокий",
    "tasks.priority.urgent" to "Срочный",
    "tasks.checklist.add" to "Добавить шаг",
    "tasks.checklist.placeholder" to "Следующий шаг",
    "tasks.checklist.empty" to "Шагов пока нет",
    "tasks.checklist.markDone" to "Отметить «{text}» выполненным",
    "tasks.checklist.markPending" to "Снять отметку с «{text}»",
    "tasks.checklist.markFailed" to "Отметить «{text}» проваленным",
    "tasks.checklist.stateFailed" to "Провален",
    "tasks.checklist.more" to "Другие действия для «{text}»",
    "tasks.comment.placeholder" to "Написать комментарий",
    "tasks.comment.send" to "Отправить",
    "tasks.comment.empty" to "Комментариев пока нет",
    "tasks.comment.hint" to "Enter — отправить, Ctrl/⌘/Shift+Enter — новая строка.",
    "tasks.columns.title" to "Колонки",
    "tasks.columns.noRename" to "Здесь колонки можно переставлять и добавлять. Переименование и удаление недоступны.",
    "tasks.columns.saveOrder" to "Сохранить порядок",
    "tasks.columns.existsHint" to "Выберите ключ, которого на доске ещё нет.",
    "tasks.gate.titleRequired" to "Сначала дайте карточке название.",
    "tasks.gate.columnsRequired" to "У доски должна быть хотя бы одна колонка.",
    "tasks.gate.nameRequired" to "Сначала дайте доске название.",
    "tasks.gate.commentEmpty" to "Сначала напишите текст.",
    "tasks.scope.unresolved" to "Не удалось определить, какому воркспейсу принадлежит доска. Выберите воркспейс и повторите.",
    "tasks.dialog.dismiss" to "Закрыть",
    "tasks.ui.move_up" to "Выше",
    "tasks.ui.move_down" to "Ниже",
    "tasks.ui.move_up_named" to "Поднять «{name}»",
    "tasks.ui.move_down_named" to "Опустить «{name}»",
    "tasks.ui.due.format" to "ГГГГ-ММ-ДД",
    "tasks.ui.due.invalid" to "Введите дату в виде ГГГГ-ММ-ДД.",
    "tasks.ui.task.read_only" to "Эту карточку можно читать, но не менять.",
    "tasks.ui.task.stale" to "Показана карточка, загруженная ранее.",
    "tasks.ui.step.text_required" to "Сначала опишите шаг.",
    "tasks.ui.column.name_required" to "Сначала дайте колонке название.",
    "tasks.ui.comment.unknown_author" to "Автор неизвестен",
    "tasks.ui.date" to "{day} {month} {year}",
    "tasks.ui.month.1" to "янв.",
    "tasks.ui.month.2" to "февр.",
    "tasks.ui.month.3" to "мар.",
    "tasks.ui.month.4" to "апр.",
    "tasks.ui.month.5" to "мая",
    "tasks.ui.month.6" to "июн.",
    "tasks.ui.month.7" to "июл.",
    "tasks.ui.month.8" to "авг.",
    "tasks.ui.month.9" to "сент.",
    "tasks.ui.month.10" to "окт.",
    "tasks.ui.month.11" to "нояб.",
    "tasks.ui.month.12" to "дек.",
)

/** This library's copy in English and Russian. */
public val TasksUiBundle: I18nBundle = I18nBundle(namespace = "tasks", locales = mapOf("en" to { EN }, "ru" to { RU }))

/** The error catalogs of this library: the contract's English texts and the Russian ones ([TasksErrorTextsRu]). */
public fun tasksErrorCatalogs(): List<ErrorCatalog> = listOf(TasksErrorCatalog, TasksErrorTextsRu)
