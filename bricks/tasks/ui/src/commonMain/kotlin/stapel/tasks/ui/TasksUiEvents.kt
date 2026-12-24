package stapel.tasks.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/**
 * What the kanban screens record: outcomes the server confirmed, not presses. Titles, texts and ids of
 * boards, cards and people are never props.
 */
public object TasksUiEvents : EventCatalog("tasks") {
    /** A board was created. */
    public val BoardCreated: StapelEvent = event("tasks.board.created", "A board was created", "preset" to "the preset's key, or custom")

    /** A card was created. */
    public val TaskCreated: StapelEvent = event("tasks.task.created", "A card was created")

    /** A move of a card ended. */
    public val TaskMoved: StapelEvent = event("tasks.task.moved", "A move of a card ended", "outcome" to "applied, deferred, denied or failed")

    /** The assignees of a card were replaced. */
    public val TaskAssigned: StapelEvent = event("tasks.task.assigned", "The assignees of a card were replaced", "count" to "how many there are now")

    /** A comment was added. */
    public val CommentAdded: StapelEvent = event("tasks.comment.added", "A comment was added to a card")

    /** The state of a checklist step was set. */
    public val ChecklistStateChanged: StapelEvent = event(
        "tasks.checklist.state_changed",
        "The state of a checklist step was set",
        "state" to "pending, done or failed",
    )

    /** A read was asked for again. */
    public val LoadRetried: StapelEvent = event(
        "tasks.load.retried",
        "A screen was read again by the person",
        "screen" to "boards, board or task",
        "via" to "pull (the gesture), stale (the notice) or retry (the failed-load action)",
    )
}
