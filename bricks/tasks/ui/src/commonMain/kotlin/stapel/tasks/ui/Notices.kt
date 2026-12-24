package stapel.tasks.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import stapel.runtime.Untracked
import stapel.tasks.error.TasksError
import stapel.ui.ErrorState
import stapel.ui.StapelBanner
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.StapelTone
import stapel.ui.stapelString

internal val DraftEdit = Untracked("edits a draft; the saved result is recorded")

/** A read that left nothing to show: the app's view of it, or the error with a retry. */
@Composable
internal fun ReadFailed(error: TasksError, screen: String, modifier: Modifier = Modifier, onRetry: () -> Unit) {
    if (LocalTasksSlots.current.failure?.failure(TasksFailure(error, stale = false, retry = onRetry)) == true) return
    ErrorState(
        error, modifier,
        retry = TrackedAction(onRetry, TasksUiEvents.LoadRetried.with("screen" to screen, "via" to "retry")),
        testTag = TasksTestTags.ERROR,
    )
}

/** Earlier data is shown because the last read failed. */
@Composable
internal fun StaleNotice(error: TasksError, screen: String, modifier: Modifier = Modifier, message: String = stapelString(TasksStrings.BoardStale), onRetry: () -> Unit) {
    if (LocalTasksSlots.current.failure?.failure(TasksFailure(error, stale = true, retry = onRetry)) == true) return
    StapelBanner(
        StapelTone.Warning, message, modifier, detail = errorMessage(error),
        action = ButtonSpec(
            stapelString(TasksStrings.BoardStaleRetry), onRetry, variant = ButtonVariant.Secondary,
            event = TasksUiEvents.LoadRetried.with("screen" to screen, "via" to "stale"),
        ),
        testTag = TasksTestTags.STALE,
    )
}
