package stapel.tasks.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import stapel.ui.StapelTheme

internal val TextFieldState.value: String get() = text.toString()

/** An editable copy of [served]. A new served text replaces it unless the person has typed something else. */
@Composable
internal fun rememberDraft(served: String): TextFieldState {
    val draft = rememberTextFieldState(served)
    var seen by rememberSaveable { mutableStateOf(served) }
    LaunchedEffect(served) {
        if (served == seen) return@LaunchedEffect
        if (draft.value == seen || draft.value.trim() == served) draft.setTextAndPlaceCursorAtEnd(served)
        seen = served
    }
    return draft
}

/** Empties [draft] when [saved], a counter of successes, grows. */
@Composable
internal fun ClearWhenSaved(draft: TextFieldState, saved: Int) {
    var seen by rememberSaveable { mutableIntStateOf(saved) }
    LaunchedEffect(saved) {
        if (saved > seen) draft.clearText()
        seen = saved
    }
}

/** Refuses an empty text with a reason that goes away on typing. */
internal class Attempt(private val draft: TextFieldState) {
    var refused: Boolean by mutableStateOf(false)

    fun run(send: (String) -> Unit) {
        val text = draft.value.trim()
        refused = text.isEmpty()
        if (!refused) send(text)
    }
}

@Composable
internal fun rememberAttempt(draft: TextFieldState): Attempt {
    val attempt = remember(draft) { Attempt(draft) }
    LaunchedEffect(draft) { snapshotFlow { draft.value }.distinctUntilChanged().drop(1).collect { attempt.refused = false } }
    return attempt
}

/** Runs [action] when the focus leaves the field. */
@Composable
internal fun Modifier.onBlur(action: () -> Unit): Modifier {
    val had = remember { booleanArrayOf(false) }
    return onFocusChanged {
        if (had[0] && !it.hasFocus) action()
        had[0] = it.hasFocus
    }
}

/** The scrolling body of a dialog. The dialog itself does not scroll, so the body leaves [actions] of the height to its buttons. */
@Composable
internal fun DialogBody(actions: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) {
    val window = LocalWindowInfo.current.containerSize.height
    Column(
        Modifier.layout { measurable, constraints ->
            val height = if (constraints.hasBoundedHeight) constraints.maxHeight else window
            val room = (height - actions.roundToPx()).coerceAtLeast(0)
            val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = room))
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3),
        content = content,
    )
}
