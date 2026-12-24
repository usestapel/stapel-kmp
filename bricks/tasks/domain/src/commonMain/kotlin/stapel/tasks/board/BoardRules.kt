package stapel.tasks.board

import stapel.tasks.api.model.BoardCardsResponse
import stapel.tasks.api.model.ColumnResponse
import stapel.tasks.api.model.TaskResponse
import kotlin.time.Instant

/** Cards by column key, in display order. Every column of the board has an entry, possibly empty. */
public typealias BoardCards = Map<String, List<TaskResponse>>

/**
 * Compares two card positions. A position is a decimal string and is compared digit by digit: as a
 * `Double` two distinct positions become equal after a few hundred moves and the cards swap on every read.
 * Text that is not a decimal counts as zero.
 */
public fun comparePositions(a: String, b: String): Int = Decimal.parse(a).compareTo(Decimal.parse(b))

private class Decimal(private val negative: Boolean, private val whole: String, private val fraction: String) : Comparable<Decimal> {
    private val isZero: Boolean get() = whole.isEmpty() && fraction.isEmpty()

    override fun compareTo(other: Decimal): Int {
        val left = negative && !isZero
        val right = other.negative && !other.isZero
        return when {
            left != right -> if (left) -1 else 1
            left -> other.magnitude(this)
            else -> magnitude(other)
        }
    }

    /** Leading zeros of [whole] and trailing zeros of [fraction] are gone, so text order is number order. */
    private fun magnitude(other: Decimal): Int = when {
        whole.length != other.whole.length -> whole.length.compareTo(other.whole.length)
        whole != other.whole -> whole.compareTo(other.whole)
        else -> fraction.compareTo(other.fraction)
    }

    companion object {
        private val Form = Regex("""([+-]?)(\d*)(?:\.(\d*))?""")

        fun parse(text: String): Decimal {
            val match = Form.matchEntire(text.trim()) ?: return Decimal(negative = false, whole = "", fraction = "")
            val (sign, whole, fraction) = match.destructured
            return Decimal(sign == "-", whole.trimStart('0'), fraction.trimEnd('0'))
        }
    }
}

/** The order of cards in a column: position, then age, then id. Total, so a sort never leaves two cards unordered. */
public val CardOrder: Comparator<TaskResponse> = Comparator { a, b ->
    val position = comparePositions(a.position, b.position)
    val age = (a.createdAt ?: Instant.DISTANT_PAST).compareTo(b.createdAt ?: Instant.DISTANT_PAST)
    when {
        position != 0 -> position
        age != 0 -> age
        else -> a.id.compareTo(b.id)
    }
}

/** The board's columns in display order. */
public fun orderedColumns(cards: BoardCardsResponse): List<ColumnResponse> = cards.columns.orEmpty().sortedBy { it.order }

/**
 * Cards by column. An empty column keeps its entry; cards of a column the board does not have are left
 * out (there is nowhere to draw them).
 */
public fun assembleBoard(cards: BoardCardsResponse): BoardCards =
    orderedColumns(cards).associate { it.key to cards.cards.orEmpty()[it.key].orEmpty().sortedWith(CardOrder) }

/** The column [taskId] is in, or null when the card is not on the board. */
public fun BoardCards.columnOf(taskId: String): String? = entries.firstOrNull { (_, cards) -> cards.any { it.id == taskId } }?.key

/** The card [taskId], or null when it is not on the board. */
public fun BoardCards.card(taskId: String): TaskResponse? = values.firstNotNullOfOrNull { cards -> cards.firstOrNull { it.id == taskId } }

/**
 * The board with [taskId] at [index] of [toColumn] (counted without the card itself; null = at the end).
 * The position is left alone: only the server can choose it. Unchanged when the card or column is unknown.
 */
public fun applyMove(board: BoardCards, taskId: String, toColumn: String, index: Int?, category: String?): BoardCards {
    val card = board.card(taskId)
    if (card == null || toColumn !in board) return board
    return board.mapValues { (key, cards) ->
        val others = cards.filterNot { it.id == taskId }
        if (key != toColumn) return@mapValues others
        val at = (index ?: others.size).coerceIn(0, others.size)
        others.take(at) + card.copy(column = toColumn, category = category ?: card.category) + others.drop(at)
    }
}

/** The cards whose title contains [text] (letter case ignored). The backend has no card search. */
public fun filterByText(board: BoardCards, text: String): BoardCards {
    val needle = text.trim()
    return if (needle.isEmpty()) board else board.mapValues { (_, cards) -> cards.filter { it.title.contains(needle, ignoreCase = true) } }
}

/**
 * Steps done and in total.
 *
 * @property done steps marked done.
 * @property total all steps.
 */
public data class ChecklistProgress(val done: Int, val total: Int)

/** Progress of the card's checklist; null when it has none. */
public fun checklistProgress(card: TaskResponse): ChecklistProgress? =
    card.checklist?.takeIf { it.isNotEmpty() }?.let { items -> ChecklistProgress(items.count { it.state == ChecklistState.Done.wire }, items.size) }

/** The states of a checklist step. */
public enum class ChecklistState(
    /** The value in requests and answers. */
    public val wire: String,
) {
    /** Not done yet. */
    Pending("pending"),

    /** Done. */
    Done("done"),

    /** Tried and failed. */
    Failed("failed"),
    ;

    /** Lookup. */
    public companion object {
        /** The state named [wire]; an unknown one is [Pending]. */
        public fun of(wire: String): ChecklistState = entries.firstOrNull { it.wire == wire } ?: Pending
    }
}

/** The fixed column categories, in the order a form offers them. */
public val ColumnCategories: List<String> = listOf("backlog", "active", "review", "waiting", "done")

/**
 * A column being created.
 *
 * @property name the display name.
 * @property category one of [ColumnCategories].
 * @property wipLimit the most cards the column should hold; null = no limit.
 * @property key the stable key; blank = made from [name] ([columnKey]).
 */
public data class ColumnDraft(
    val name: String = "",
    val category: String = "backlog",
    val wipLimit: Int? = null,
    val key: String = "",
) {
    /** The key sent to the server. */
    val effectiveKey: String get() = columnKey(key.ifBlank { name })
}

/**
 * A column key from [text]: ASCII letters and digits in lower case, everything else as one underscore. A
 * name with other letters gets a suffix made from the whole name, so that every name has a key and two such
 * names have different ones. Blank text has none ("").
 */
public fun columnKey(text: String): String {
    val name = text.trim().lowercase()
    if (name.none { it.isLetterOrDigit() }) return ""
    val ascii = name.split(NotAscii).filter { it.isNotEmpty() }.joinToString("_").take(MAX_SLUG).trim('_')
    if (name.none { it.isLetterOrDigit() && it !in 'a'..'z' && it !in '0'..'9' }) return ascii
    val hash = name.fold(FNV_OFFSET) { acc, c -> (acc xor c.code.toUInt()) * FNV_PRIME }.toString(radix = 16).padStart(8, '0')
    return listOf(ascii.ifEmpty { "column" }, hash).joinToString("_")
}

private val NotAscii = Regex("[^a-z0-9]+")

/** The server keeps 64 characters; the suffix takes nine. */
private const val MAX_SLUG = 55
private const val FNV_OFFSET: UInt = 2166136261u
private const val FNV_PRIME: UInt = 16777619u
