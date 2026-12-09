package stapel.runtime

/**
 * What one committed interaction (a tap, a toggle, a selection, a refresh, a settled swipe) records:
 * exactly one of three outcomes, the same three the web's `interaction-needs-event` rule knows.
 *
 * - tracked: a declared [StapelEvent] (bare, or [StapelEvent.with] props as a [TrackedEvent]);
 * - part of a declared flow: [FlowStep] — the flow machine already emits `flow.<id>.<step>`, so the
 *   interaction itself emits nothing (it would count the step twice);
 * - deliberately untracked: [Untracked] with its reason.
 *
 * UI components take it as their spec's `event`; `tracked(…)` in `stapel-ui` wraps a raw handler with it.
 */
public sealed interface Tracking

/**
 * A declared analytics event (the web's `defineEvent`): a namespaced [name] `<area>.<object>.<action>`
 * (lower case, digits and `_` inside a segment), a [description], and the [props] it may carry (name to
 * description). Declared once in a module's [EventCatalog]; code refers to the catalogue's property,
 * so a misspelt event does not compile and a malformed name fails the catalogue's first use.
 */
public class StapelEvent internal constructor(
    /** The wire name. */
    public val name: String,
    /** What the event means (for the registry and the report). */
    public val description: String,
    /** Declared props: name to description. */
    public val props: Map<String, String>,
) : Tracking {
    /** This event with [props] bound (each must be declared). */
    public fun with(vararg props: Pair<String, String>): TrackedEvent = TrackedEvent(this, props.toMap())

    /** This event with [props] bound (each must be declared). */
    public fun with(props: Map<String, String>): TrackedEvent = TrackedEvent(this, props)

    /** Names in [props] that this event does not declare. */
    public fun undeclared(props: Map<String, String>): Set<String> = props.keys - this.props.keys

    /** The wire name. */
    override fun toString(): String = name

    /** Holder of [NAME]. */
    public companion object {
        /** The shape of an event name: three or more lower-case segments. */
        public val NAME: Regex = Regex("""[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){2,}""")
    }
}

/** A declared [event] with bound [props]. */
public class TrackedEvent(
    /** The event. */
    public val event: StapelEvent,
    /** The bound props. */
    public val props: Map<String, String>,
) : Tracking {
    /** The name and the bound props. */
    override fun toString(): String = "${event.name}$props"
}

/**
 * The interaction is a step of the flow [flowId] (a generated `<Brick>Events` constant): its `FlowMachine`
 * reports `flow.<id>.<step>`, so the interaction emits nothing of its own.
 */
public class FlowStep(
    /** The flow id. */
    public val flowId: String,
) : Tracking {
    init {
        require(flowId.isNotBlank()) { "FlowStep: a flow id is required" }
    }

    /** `flow:<id>`. */
    override fun toString(): String = "flow:$flowId"
}

/** The interaction is deliberately not recorded, for [reason] (listed by the census as "explicitly untracked"). */
public class Untracked(
    /** Why nothing is recorded. */
    public val reason: String,
) : Tracking {
    init {
        require(reason.isNotBlank()) { "Untracked: a reason is required" }
    }

    /** `untracked:<reason>`. */
    override fun toString(): String = "untracked:$reason"
}

/**
 * Records what [tracking] says for one interaction: the event with its bound props plus [props] (facts
 * known only when it fires: a toggle's new state, a picked index); nothing for a flow step or an opt-out.
 */
public fun Analytics.track(tracking: Tracking, props: Map<String, String> = emptyMap()) {
    when (tracking) {
        is StapelEvent -> track(tracking.name, props)
        is TrackedEvent -> track(tracking.event.name, tracking.props + props)
        is FlowStep, is Untracked -> Unit
    }
}

/**
 * A module's declared events (the web's per-package `events.json`): an `object` whose properties are
 * created with [event], in the module's [area] (every name starts with `<area>.`). A malformed or
 * duplicate name throws when the catalogue is first used, so the module's tests fail.
 *
 * ```kotlin
 * public object ShellEvents : EventCatalog("shell") {
 *     public val TabSelected: StapelEvent = event("shell.tab.selected", "A destination of the primary navigation was picked", "destination" to "Destination id")
 * }
 * ```
 */
public abstract class EventCatalog(
    /** The first segment of every name. */
    public val area: String,
) {
    private val declared = mutableListOf<StapelEvent>()

    /** Every event, in declaration order. */
    public val events: List<StapelEvent> get() = declared.toList()

    /** Event names, for `AnalyticsOptions.registry`. */
    public val registry: Set<String> get() = declared.mapTo(LinkedHashSet()) { it.name }

    /** Declares an event of this catalogue. */
    protected fun event(name: String, description: String, vararg props: Pair<String, String>): StapelEvent {
        require(StapelEvent.NAME.matches(name)) { "$name: an event name is <area>.<object>.<action> in lower case" }
        require(name.startsWith("$area.")) { "$name: an event of the $area catalogue starts with \"$area.\"" }
        require(description.isNotBlank()) { "$name: an event needs a description" }
        require(declared.none { it.name == name }) { "$name: declared twice" }
        require(props.all { (k, v) -> k.isNotBlank() && v.isNotBlank() }) { "$name: every prop needs a name and a description" }
        return StapelEvent(name, description, props.toMap()).also { declared += it }
    }
}
