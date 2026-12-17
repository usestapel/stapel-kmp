@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.runtime.Analytics
import stapel.runtime.StapelEvent
import stapel.runtime.Tracking
import stapel.runtime.Untracked
import stapel.runtime.track

/**
 * The analytics every interaction of the subtree records through. `stapel-app` provides the bound
 * `Analytics` (the `stapel-analytics` hub when installed); the default records nothing, so previews,
 * stories and tests need no setup (a test provides a `RecordingAnalytics` to assert).
 */
public val LocalStapelAnalytics: ProvidableCompositionLocal<Analytics> = staticCompositionLocalOf { Analytics.Noop }

/**
 * Wraps [handler] so one call records [tracking] (the event, nothing for a `FlowStep` or `Untracked`)
 * and then runs it: `onClick = tracked(ShopEvents.OrderOpened.with("id" to id)) { open(id) }`. For a
 * skin component prefer its spec's `event` (the component records it); `tracked` is for raw modifiers
 * and gesture callbacks. The returned function is stable across recompositions.
 */
@Composable
public fun tracked(tracking: Tracking, handler: () -> Unit): () -> Unit {
    val analytics = LocalStapelAnalytics.current
    val latest by rememberUpdatedState(handler)
    val what by rememberUpdatedState(tracking)
    return remember(analytics) {
        {
            analytics.track(what)
            latest()
        }
    }
}

/** [tracked] with [props] bound to [event] (each declared by it). */
@Composable
public fun tracked(event: StapelEvent, props: Map<String, String>, handler: () -> Unit): () -> Unit =
    tracked(event.with(props), handler)

/**
 * Wraps a handler of one argument; [props] is computed from that argument when it fires (a picked
 * index, a new state): `onValueChange = tracked(E, { on: Boolean -> mapOf("on" to "$on") }) { … }`.
 */
@Composable
public fun <T> tracked(event: StapelEvent, props: (T) -> Map<String, String>, handler: (T) -> Unit): (T) -> Unit {
    val analytics = LocalStapelAnalytics.current
    val latest by rememberUpdatedState(handler)
    val latestProps by rememberUpdatedState(props)
    val what by rememberUpdatedState(event)
    return remember(analytics) {
        { value ->
            analytics.track(what, latestProps(value))
            latest(value)
        }
    }
}

/**
 * The outcome for a spec whose handler already records: it is wrapped by [tracked], or emits through
 * [rememberTrack], where the committed value is known. Name the event once, where the handler is born.
 */
public val HandlerRecords: Tracking = Untracked.unmarked("the handler records")

/** A handler with the event it records: an optional action of a component is a nullable [TrackedAction], so the two are never apart. */
public class TrackedAction(
    /** What the action does. */
    public val onAction: () -> Unit,
    /** What it records (`Untracked(reason)` to opt out). */
    public val event: Tracking,
)

/** Records one interaction outcome; see [rememberTrack]. */
public fun interface Track {
    /** Records [tracking] with [props] computed when the interaction committed. */
    public operator fun invoke(tracking: Tracking, props: Map<String, String>)

    /** Records [tracking] with no extra props. */
    public operator fun invoke(tracking: Tracking): Unit = invoke(tracking, emptyMap())
}

/**
 * The emitter for a whole-site gesture without a commit callback of its own: call it where the outcome
 * is decided — when an `anchoredDraggable` settles on a new anchor, when a pointer-input loop recognises
 * a swipe, when a long-press selection commits. Never per movement (a scroll or drag delta is not a
 * decision). Safe to call outside composition (from a gesture coroutine).
 */
@Composable
public fun rememberTrack(): Track {
    val analytics = LocalStapelAnalytics.current
    return remember(analytics) { Track { tracking, props -> analytics.track(tracking, props) } }
}
