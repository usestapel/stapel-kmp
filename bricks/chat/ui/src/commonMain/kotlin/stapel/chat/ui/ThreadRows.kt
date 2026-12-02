package stapel.chat.ui

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import stapel.chat.model.ChatMessage
import stapel.chat.presentation.ThreadItem

/** One row of the drawn thread, oldest first. */
internal sealed interface ThreadRow {
    /** The lazy list key (stable across recompositions). */
    val key: String

    /** A day chip above the first row of [day]. */
    data class Day(val day: LocalDate) : ThreadRow {
        override val key: String get() = "day:$day"
    }

    /** A system line (its body is a marker key). */
    data class System(val message: ChatMessage) : ThreadRow {
        override val key: String get() = "sys:${message.id}"
    }

    /**
     * A bubble: a committed message or a pending send.
     *
     * @property groupedAbove the row above is a bubble of the same side on the same day.
     * @property tail no bubble of the same side follows on the same day (the last of its run).
     * @property firstOfRun the first bubble of a run from someone else (where a group shows the name).
     */
    data class Bubble(val item: ThreadItem, val groupedAbove: Boolean, val tail: Boolean, val firstOfRun: Boolean) : ThreadRow {
        override val key: String
            get() = when (item) {
                is ThreadItem.Message -> "m:${item.message.id}"
                is ThreadItem.Pending -> "p:${item.entry.clientMsgId}"
            }

        /** The committed message, or null for a pending send. */
        val message: ChatMessage? get() = (item as? ThreadItem.Message)?.message

        /** The viewer's side. */
        val mine: Boolean get() = item !is ThreadItem.Message || item.mine
    }
}

private fun ThreadItem.sender(): String = when (this) {
    is ThreadItem.Message -> if (mine) "self" else "user:" + message.senderId.orEmpty()
    is ThreadItem.Pending -> "self"
}

private fun ThreadItem.day(zone: TimeZone): LocalDate = when (this) {
    is ThreadItem.Message -> dayOf(message.createdAt, zone)
    is ThreadItem.Pending -> dayOf(entry.createdAt, zone)
}

private fun ThreadItem.isSystem(): Boolean = this is ThreadItem.Message && message.kind == "system"

/**
 * The thread's rows, oldest first: a day chip before each day's first row (before the oldest loaded day
 * only when nothing older exists: the page above may continue it), bubbles grouped into runs of one
 * side on one day, system lines as chips that break runs.
 */
internal fun threadRows(items: List<ThreadItem>, zone: TimeZone, hasOlder: Boolean): List<ThreadRow> {
    val rows = ArrayList<ThreadRow>(items.size + 4)
    var previousDay: LocalDate? = null
    for ((i, item) in items.withIndex()) {
        val day = item.day(zone)
        if (day != previousDay && (previousDay != null || !hasOlder)) rows += ThreadRow.Day(day)
        if (item.isSystem()) {
            rows += ThreadRow.System((item as ThreadItem.Message).message)
            previousDay = day
            continue
        }
        val before = items.getOrNull(i - 1)
        val after = items.getOrNull(i + 1)
        fun sameRun(other: ThreadItem?) = other != null && !other.isSystem() && other.sender() == item.sender() && other.day(zone) == day
        val groupedAbove = sameRun(before)
        rows += ThreadRow.Bubble(item, groupedAbove = groupedAbove, tail = !sameRun(after), firstOfRun = !groupedAbove)
        previousDay = day
    }
    return rows
}
