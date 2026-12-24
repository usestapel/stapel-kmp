package stapel.tasks.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import stapel.tasks.error.TasksError
import stapel.ui.skin.ChipKind
import stapel.ui.StapelChip
import kotlin.time.Instant

/** The people of the app. This library knows user ids only. */
@Stable
public interface TasksPeople {
    /** The name of [userId], or null while it is not known (the first characters of the id are shown). */
    @Composable
    public fun name(userId: String): String?

    /** Draws [userId] on a card and in the card's sheet; a chip with the name by default. */
    @Composable
    public fun Person(userId: String) {
        StapelChip(personLabel(userId), kind = ChipKind.Status)
    }

    /** Defaults. */
    public companion object {
        /** Knows nobody. */
        public val None: TasksPeople = object : TasksPeople {
            @Composable
            override fun name(userId: String): String? = null
        }
    }
}

/** Chooses the assignees of a card: the app's own people picker. */
public fun interface TasksAssigneePicker {
    /**
     * Draws the chosen people and the way to change them.
     *
     * @param value the assignees' user ids.
     * @param enabled false when the card may not be changed.
     * @param onChange takes the complete new list.
     */
    @Composable
    public fun Picker(value: List<String>, enabled: Boolean, onChange: (List<String>) -> Unit)
}

/**
 * A read that failed.
 *
 * @property error why.
 * @property stale true when earlier data is still shown under it.
 * @property retry reads again.
 */
public class TasksFailure(public val error: TasksError, public val stale: Boolean, public val retry: () -> Unit)

/** The app's own view of a failed read. */
public fun interface TasksErrorView {
    /** Draws [failure] and returns true, or draws nothing and returns false to keep this library's view. */
    @Composable
    public fun failure(failure: TasksFailure): Boolean
}

/** Draws the fields a board defines beyond the fixed ones (the app's attributes library). */
public fun interface TasksFeatures {
    /**
     * Draws the fields of one card.
     *
     * @param definitions the board's field definitions, as served.
     * @param values the card's values, as served.
     */
    @Composable
    public fun Fields(definitions: List<JsonElement>, values: JsonObject)
}

/**
 * What the app puts into the screens.
 *
 * @property people names and faces.
 * @property assignees the people picker; null = assignees can be read but not changed.
 * @property back drawn before a board's name in place of the back button; null = the back button.
 * @property failure the app's view of a failed read; null = this library's.
 * @property features the fields a board defines; null = they are not shown.
 */
@Stable
public class TasksSlots(
    public val people: TasksPeople = TasksPeople.None,
    public val assignees: TasksAssigneePicker? = null,
    public val back: (@Composable () -> Unit)? = null,
    public val failure: TasksErrorView? = null,
    public val features: TasksFeatures? = null,
) {
    /** Defaults. */
    public companion object {
        /** No slot filled. */
        public val None: TasksSlots = TasksSlots()
    }
}

/** The slots of the subtree. */
public val LocalTasksSlots: ProvidableCompositionLocal<TasksSlots> = staticCompositionLocalOf { TasksSlots.None }

/**
 * The moment and the zone dates are shown in.
 *
 * @property now the current moment; null = unknown (nothing is overdue).
 * @property zone the person's time zone.
 */
public class TasksClock(public val now: Instant?, public val zone: TimeZone)

/** The clock of the subtree; without one nothing is overdue and dates are UTC. */
public val LocalTasksClock: ProvidableCompositionLocal<TasksClock> = staticCompositionLocalOf { TasksClock(null, TimeZone.UTC) }
