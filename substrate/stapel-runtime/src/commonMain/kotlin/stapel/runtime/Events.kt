package stapel.runtime

import stapel.result.InternalStapelApi

/**
 * What one committed interaction (a tap, a toggle, a selection, a refresh, a settled swipe) records:
 * exactly one of three outcomes, the same three the web's `interaction-needs-event` rule knows.
 *
 * - tracked: a declared [StapelEvent] (bare, [StapelEvent.with] props or [StapelEvent.at] a key, as a
 *   [TrackedEvent]);
 * - part of a declared flow: [FlowStep] — the flow machine already emits `flow.<id>.<step>`, so the
 *   interaction itself emits nothing (it would count the step twice);
 * - deliberately untracked: [Untracked] with its [Mark] and a reason from the closed list.
 *
 * A [Mark] alone tags without recording (a landmark a test reads). Every outcome carries the element's
 * identity, [id], from which its test tag is derived: there is no second namespace.
 *
 * UI components take it as their spec's `event`; `tracked(…)` and `stapel.ui.interaction` in `stapel-ui`
 * wrap raw handlers with it.
 */
public sealed interface Tracking {
    /**
     * The element's identity, the test tag derived from it: `<name>` or `<name>#<key>`; null for an outcome
     * declared without one (the deprecated free-text [Untracked] and [FlowStep] forms, library sentinels).
     */
    public val id: String?
}

/** The shape of an instance key: a stable business key (entity id, enum value, slug), 1–64 characters of `[A-Za-z0-9_-]`. */
private val KEY: Regex = Regex("""[A-Za-z0-9_-]{1,64}""")

private fun requireKey(name: String, key: String): String {
    require(KEY.matches(key)) { "$name: the key \"$key\" is not 1-64 characters of [A-Za-z0-9_-] (use a stable business key)" }
    return key
}

private fun keyed(name: String, key: String?): String = if (key == null) name else "$name#$key"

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
    /** The name: an unkeyed event tags its element with it. */
    override val id: String get() = name

    /** This event with [props] bound (each must be declared). */
    public fun with(vararg props: Pair<String, String>): TrackedEvent = TrackedEvent(this, props.toMap())

    /** This event with [props] bound (each must be declared). */
    public fun with(props: Map<String, String>): TrackedEvent = TrackedEvent(this, props)

    /**
     * This event for one instance of a repeated element: the tag becomes `<name>#<key>`. [key] is a stable
     * business key matching `[A-Za-z0-9_-]{1,64}` (throws otherwise). The key is not sent: an event that
     * needs it on the wire declares a prop and binds it with [with].
     */
    public fun at(key: String): TrackedEvent = TrackedEvent(this, emptyMap(), key)

    /** Names in [props] that this event does not declare ([KIND_PROP], the seam's, is declared by every event). */
    public fun undeclared(props: Map<String, String>): Set<String> = props.keys - this.props.keys - KIND_PROP

    /** The wire name. */
    override fun toString(): String = name

    /** Holder of [NAME]. */
    public companion object {
        /** The shape of an event or mark name: three to six lower-case segments. */
        public val NAME: Regex = Regex("""[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){2,5}""")
    }
}

/** A declared [event] with bound [props] and, for one instance of a repeated element, its [key]. */
public class TrackedEvent(
    /** The event. */
    public val event: StapelEvent,
    /** The bound props. */
    public val props: Map<String, String>,
    /** The instance key (see [StapelEvent.at]), or null. */
    public val key: String?,
) : Tracking {
    /** An unkeyed event with bound [props]. */
    public constructor(event: StapelEvent, props: Map<String, String>) : this(event, props, null)

    init {
        if (key != null) requireKey(event.name, key)
    }

    /** `<name>` or `<name>#<key>`. */
    override val id: String get() = keyed(event.name, key)

    /** This event for the instance [key] (see [StapelEvent.at]), its props kept. */
    public fun at(key: String): TrackedEvent = TrackedEvent(event, props, key)

    /** The name, the key and the bound props. */
    override fun toString(): String = "$id$props"
}

/**
 * A declared landmark: tags an element without recording anything (a status chip, a total a test reads,
 * a control that steps a flow, an element opted out with [Untracked]). Declared by [EventCatalog.mark],
 * with the grammar of an event name; a mark and an event never share a name.
 */
public class Mark internal constructor(
    /** The name. */
    public val name: String,
    /** What the element is. */
    public val description: String,
    /** The instance key (see [at]), or null. */
    public val key: String?,
) : Tracking {
    /** `<name>` or `<name>#<key>`. */
    override val id: String get() = keyed(name, key)

    /** This mark for one instance of a repeated element (see [StapelEvent.at]); throws on a malformed key. */
    public fun at(key: String): Mark = Mark(name, description, requireKey(name, key))

    /** The identity. */
    override fun toString(): String = "mark:$id"
}

/**
 * Why an interaction is deliberately not recorded: a closed list (free text is not an outcome).
 * Dismissals, navigation, filters and "opens a dialog" are events, not opt-outs.
 */
public enum class UntrackedReason(
    /** The name in the registry and the census. */
    public val wire: String,
) {
    /** A per-keystroke change; the field's commit (`edit` on blur) is the event. */
    Typing("typing"),

    /** A move, hover or drag delta; the commit is the event. */
    Stream("stream"),

    /** The handler is forwarded; the leaf that receives it records. */
    Passthrough("passthrough"),

    /** A container that scrolls only to fit a small screen. */
    Overflow("overflow"),
}

/**
 * The interaction is a step of the flow [flowId] (a generated `<Brick>Events` constant): its `FlowMachine`
 * reports `flow.<id>.<step>`, so the interaction emits nothing of its own; [mark] tags the control.
 */
public class FlowStep private constructor(
    /** The flow id. */
    public val flowId: String,
    /** The control's identity, or null for the deprecated unmarked form. */
    public val mark: Mark?,
    @Suppress("UNUSED_PARAMETER") marker: Unit,
) : Tracking {
    /** A control stepping the flow [flowId], tagged by [mark]. */
    public constructor(flowId: String, mark: Mark) : this(flowId, mark, Unit)

    /** A flow step without an identity: its control is not tagged. */
    @Deprecated("Declare a mark for the control: FlowStep(flowId, mark)")
    public constructor(flowId: String) : this(flowId, null, Unit)

    init {
        require(flowId.isNotBlank()) { "FlowStep: a flow id is required" }
    }

    override val id: String? get() = mark?.id

    /** `flow:<id>`. */
    override fun toString(): String = "flow:$flowId"
}

/**
 * The interaction is deliberately not recorded, for [reason] from the closed list; [mark] tags the element
 * (listed by the census as "explicitly untracked").
 */
public class Untracked private constructor(
    /** The element's identity, or null for the deprecated free-text form. */
    public val mark: Mark?,
    /** Why nothing is recorded, or null for the deprecated free-text form. */
    public val reason: UntrackedReason?,
    /** The reason as text: [UntrackedReason.wire], or the free text of the deprecated form. */
    public val note: String,
) : Tracking {
    /** The element tagged by [mark] records nothing, for [reason]. */
    public constructor(mark: Mark, reason: UntrackedReason) : this(mark, reason, reason.wire)

    /** An opt-out with a free-text reason and no identity: its element is not tagged. */
    @Deprecated("Declare a mark and pick a reason from the closed list: Untracked(mark, UntrackedReason.X)")
    public constructor(reason: String) : this(null, null, reason)

    init {
        require(note.isNotBlank()) { "Untracked: a reason is required" }
    }

    override val id: String? get() = mark?.id

    /** `untracked:<note>`. */
    override fun toString(): String = "untracked:$note"

    /** Holder of [unmarked]. */
    public companion object {
        /**
         * A sentinel opt-out of a library (a skin-drawn control whose handler the theme already armed, a
         * spec without a handler): no identity, so it never tags. Not for app code.
         */
        @InternalStapelApi
        public fun unmarked(note: String): Untracked = Untracked(null, null, note)
    }
}

/**
 * The prop the seam sends the [InteractionKind] in (the collector's top-level `kind` is track / page /
 * identify, so the interaction kind travels in the props). Reserved: no event declares a prop of this name.
 */
public const val KIND_PROP: String = "kind"

/** How a committed interaction was made: the seam sets it from the handler it wraps and sends it as the prop [KIND_PROP]. */
public enum class InteractionKind(
    /** The wire value. */
    public val wire: String,
) {
    /** A tap or a click. */
    Click("click"),

    /** A long press. */
    LongPress("long_press"),

    /** A two-state control changed. */
    Toggle("toggle"),

    /** An option of a set was picked (a tab, a chip, a destination, a page). */
    Select("select"),

    /** A form or a keyboard action was submitted. */
    Submit("submit"),

    /** A field's text was changed (recorded once, when focus leaves the field). */
    Edit("edit"),

    /** A drag committed (a drop, a settled position). */
    Drag("drag"),

    /** A swipe committed. */
    Swipe("swipe"),

    /** A container was scrolled to a new depth. */
    Scroll("scroll"),

    /** A pull to refresh. */
    Refresh("refresh"),

    /** A keyboard shortcut. */
    Key("key"),
}

/**
 * Records what [tracking] says for one interaction: the event with its bound props plus [props] (facts
 * known only when it fires: a toggle's new state, a picked index) plus [KIND_PROP] when [kind] is given;
 * nothing for a mark, a flow step or an opt-out.
 */
public fun Analytics.track(tracking: Tracking, props: Map<String, String> = emptyMap(), kind: InteractionKind? = null) {
    val seam = if (kind == null) emptyMap() else mapOf(KIND_PROP to kind.wire)
    when (tracking) {
        is StapelEvent -> track(tracking.name, props + seam)
        is TrackedEvent -> track(tracking.event.name, tracking.props + props + seam)
        is Mark, is FlowStep, is Untracked -> Unit
    }
}

/**
 * A module's declared events and marks (the web's per-package `events.json`): an `object` whose properties
 * are created with [event] or [mark], in the module's [area] (every name starts with `<area>.`). A malformed
 * or duplicate name (a mark and an event share one namespace) throws when the catalogue is first used, so
 * the module's tests fail.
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
    private val declaredMarks = mutableListOf<Mark>()

    /** Every event, in declaration order. */
    public val events: List<StapelEvent> get() = declared.toList()

    /** Every mark, in declaration order. */
    public val marks: List<Mark> get() = declaredMarks.toList()

    /** Event names, for `AnalyticsOptions.registry` (marks record nothing, so they are not listed). */
    public val registry: Set<String> get() = declared.mapTo(LinkedHashSet()) { it.name }

    /** Declares an event of this catalogue. */
    protected fun event(name: String, description: String, vararg props: Pair<String, String>): StapelEvent {
        checkName("event", name, description)
        require(props.all { (k, v) -> k.isNotBlank() && v.isNotBlank() }) { "$name: every prop needs a name and a description" }
        require(props.none { it.first == KIND_PROP }) { "$name: the prop \"$KIND_PROP\" is reserved for the interaction kind the seam sends" }
        return StapelEvent(name, description, props.toMap()).also { declared += it }
    }

    /** Declares a mark of this catalogue: an identity that tags without recording. */
    protected fun mark(name: String, description: String): Mark {
        checkName("mark", name, description)
        return Mark(name, description, null).also { declaredMarks += it }
    }

    private fun checkName(what: String, name: String, description: String) {
        require(StapelEvent.NAME.matches(name)) { "$name: a $what name is <area>.<object>[.<part>…].<action>, 3 to 6 lower-case segments" }
        require(name.startsWith("$area.")) { "$name: a $what of the $area catalogue starts with \"$area.\"" }
        require(description.isNotBlank()) { "$name: a $what needs a description" }
        require(declared.none { it.name == name } && declaredMarks.none { it.name == name }) { "$name: declared twice (events and marks share one namespace)" }
    }
}
