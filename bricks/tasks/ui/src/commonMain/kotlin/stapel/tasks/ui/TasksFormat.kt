package stapel.tasks.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import stapel.result.StapelError
import stapel.result.text.LocaleTag
import stapel.tasks.api.model.ColumnResponse
import stapel.tasks.api.model.PriorityLevelResponse
import stapel.ui.LocalStapelErrorText
import stapel.ui.LocalStapelStrings
import stapel.ui.stapelString
import kotlin.time.Instant

/** The app's copy of [key], or null when no bundle has it. */
@Composable
internal fun translated(key: String?): String? {
    val strings = LocalStapelStrings.current
    val locale by strings.locale.collectAsState()
    return if (key.isNullOrBlank()) null else locale.let { strings.lookup(key) }
}

/** The column's name in the person's language when it has a translated key, else the name it was given. */
@Composable
internal fun columnLabel(column: ColumnResponse): String = translated(column.nameKey) ?: column.name

@Composable
internal fun categoryLabel(category: String): String = translated("tasks.category.$category") ?: category

/** The priorities offered: the served scale, or 1–4 while it is unknown. */
internal fun priorities(served: List<PriorityLevelResponse>): List<PriorityLevelResponse> = served.ifEmpty {
    listOf("low", "normal", "high", "urgent").mapIndexed { i, name -> PriorityLevelResponse(i + 1, "tasks.priority.$name") }
}

@Composable
internal fun priorityLabel(priority: Int, scale: List<PriorityLevelResponse>): String =
    translated(priorities(scale).firstOrNull { it.value == priority }?.labelKey) ?: priority.toString()

/** The app's name for [userId], or the first two characters of the id. */
@Composable
internal fun personLabel(userId: String): String = LocalTasksSlots.current.people.name(userId)?.takeIf { it.isNotBlank() } ?: userId.take(2).uppercase()

@Composable
internal fun errorMessage(error: StapelError): String {
    val locale by LocalStapelStrings.current.locale.collectAsState()
    return LocalStapelErrorText.current.describe(error, LocaleTag(locale)).message
}

/** A due date is a calendar day kept as its midnight in UTC: it is the same day in every zone. */
internal fun dueDay(due: Instant): LocalDate = due.toLocalDateTime(TimeZone.UTC).date

internal fun dueOf(day: LocalDate): Instant = day.atStartOfDayIn(TimeZone.UTC)

/** True from the day after the due date, by the person's own calendar. */
internal fun isOverdue(due: Instant, clock: TasksClock): Boolean = clock.now?.let { it.toLocalDateTime(clock.zone).date > dueDay(due) } == true

@Composable
internal fun dayLabel(day: LocalDate): String =
    stapelString(TasksUiStrings.Date, "day" to day.day, "month" to stapelString(TasksUiStrings.Months[day.month.ordinal]), "year" to day.year)

/** The day and `HH:mm` of [moment] in the person's zone. */
@Composable
internal fun momentLabel(moment: Instant, clock: TasksClock): String {
    val at = moment.toLocalDateTime(clock.zone)
    return "${dayLabel(at.date)}, ${at.hour.toString().padStart(2, '0')}:${at.minute.toString().padStart(2, '0')}"
}

