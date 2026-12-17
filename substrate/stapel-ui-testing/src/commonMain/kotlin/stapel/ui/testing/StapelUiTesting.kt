package stapel.ui.testing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performClick
import stapel.analytics.testing.RecordingAnalytics
import stapel.runtime.Analytics
import stapel.runtime.CanonViolations
import stapel.runtime.InteractionObserver
import stapel.runtime.Mark
import stapel.runtime.StapelEvent
import stapel.runtime.TrackedEvent
import stapel.runtime.Tracking
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelTestTags
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** How long [StapelUi.act] waits for an asynchronous record (a scroll's settle, a field's blur) by default. */
public val DEFAULT_SETTLE: Duration = 500.milliseconds

/** The step the settle window advances the test clock by between looks. */
private const val SETTLE_STEP_MS: Long = 50

/**
 * One Stapel UI test: its own [analytics] (every record, with the identity of the element it came from),
 * its scenario state and coverage lines. Nothing is shared between tests: make one per test, normally
 * through [setStapelContent].
 *
 * @property test the compose test it drives.
 * @property analytics what the UI recorded, as a [RecordingAnalytics] (`calls`, `tracked`).
 * @property settle how long [act] waits for a record that arrives after the action (a scroll records when the
 *   container has been still for 150 ms; a field records when focus leaves it).
 */
@OptIn(ExperimentalTestApi::class)
public class StapelUi(
    public val test: ComposeUiTest,
    public val analytics: RecordingAnalytics = RecordingAnalytics(),
    public val settle: Duration = DEFAULT_SETTLE,
) {
    /** One seam record: the event, its props and the identity of the element it came from (null for a raw `track`). */
    public class Record(
        /** The event name. */
        public val name: String,
        /** The props as sent. */
        public val props: Map<String, String>,
        /** `<name>` or `<name>#<key>` of the element, or null when the record did not come through the seam. */
        public val id: String?,
    ) {
        /** `name[#key]{props}`. */
        override fun toString(): String = "${id ?: name}$props"
    }

    private val log = mutableListOf<Record>()
    private var scenario: Pair<String, String?>? = null
    private val lines = mutableListOf<String>()

    /** Every `track` record of this test, oldest first (pages and identify calls are in [analytics] only). */
    public val records: List<Record> get() = log.toList()

    /** This test's coverage lines, oldest first. */
    public val scenarioLines: List<String> get() = lines.toList()

    /** What the UI gets as `LocalStapelAnalytics`: forwards to [analytics] and logs each record with its identity. */
    internal val bound: Analytics = object : Analytics, InteractionObserver {
        private var next: String? = null

        override fun interacted(id: String) {
            next = id
        }

        override fun track(event: String, props: Map<String, String>) {
            log += Record(event, props, next)
            next = null
            analytics.track(event, props)
        }

        override fun page(name: String, props: Map<String, String>) = analytics.page(name, props)

        override fun identify(userHash: String?) = analytics.identify(userHash)
    }

    /**
     * Acts on the element [event] identifies (for the instance [key]) with [action] (a click by default) and
     * asserts what it recorded, waiting up to [settle] for a record that arrives later:
     *
     * - an event: exactly one `track` of it, from this very element (its identity, key included: a record
     *   from another row fails), with no prop holding text;
     * - a mark, a flow step or an opt-out: no `track` at all within the settle window.
     *
     * Fails when no element, or (for a keyless identity) more than one element, carries the tag — naming
     * both paths. Appends a coverage line inside [scenario].
     */
    public fun act(
        event: Tracking,
        key: String? = null,
        action: SemanticsNodeInteraction.() -> Unit = { performClick() },
    ): SemanticsNodeInteraction {
        val tag = tagOf(event, key)
        val node = test.single(tag)
        val name = (event as? StapelEvent)?.name ?: (event as? TrackedEvent)?.event?.name
        val before = log.size
        node.action()
        test.waitForIdle()
        if (name != null) {
            awaitRecord { log.drop(before).any { it.name == name } }
            val recorded = log.drop(before).filter { it.name == name }
            check(recorded.size == 1) { "act($tag): expected exactly one record of $name, got ${recorded.size}: $recorded" }
            val record = recorded.single()
            check(record.id == tag) { "act($tag): the record of $name came from ${record.id ?: "a raw track call"}, not from $tag" }
            record.props.forEach { (prop, value) ->
                check(value.length <= 64 && value.none { it.isWhitespace() }) { "act($tag): prop $prop holds text (pii rejected $name)" }
            }
        } else {
            awaitRecord { false }
            val recorded = log.drop(before)
            check(recorded.isEmpty()) { "act($tag): ${event::class.simpleName} records nothing, but the interaction recorded $recorded" }
        }
        cover(tag, event)
        return node
    }

    /** Asserts the element [mark] (or any identity) identifies (for the instance [key]) exists, once; appends a coverage line inside [scenario]. */
    public fun see(mark: Tracking, key: String? = null): SemanticsNodeInteraction {
        val tag = tagOf(mark, key)
        val node = test.single(tag)
        cover(tag, mark)
        return node
    }

    /**
     * Runs [block] as scenario [id] (and [variant]): every [act] and [see] inside appends a JSON line
     * `{"scenario","variant","id","kind"}` (`kind`: `event` for a recording event, `mark` otherwise — the
     * web's line) to [scenarioLines] and, where the platform has a file system (JVM, Android host tests), to
     * the file named by the system property `stapel.uicanon.coverage` (default `build/ui-canon/coverage.jsonl`).
     */
    public fun <T> scenario(id: String, variant: String? = null, block: StapelUi.() -> T): T {
        require(id.isNotBlank()) { "a scenario needs an id" }
        val previous = scenario
        scenario = id to variant
        try {
            return block()
        } finally {
            scenario = previous
        }
    }

    /** Advances the test clock in steps until [done] or the settle window is over. */
    private fun awaitRecord(done: () -> Boolean) {
        var waited = 0L
        while (!done() && waited < settle.inWholeMilliseconds) {
            test.mainClock.advanceTimeBy(SETTLE_STEP_MS)
            test.waitForIdle()
            waited += SETTLE_STEP_MS
        }
    }

    private fun cover(id: String, tracking: Tracking) {
        val (name, variant) = scenario ?: return
        val kind = if (tracking is StapelEvent || tracking is TrackedEvent) "event" else "mark"
        val line = "{\"scenario\":${json(name)},\"variant\":${variant?.let(::json) ?: "null"},\"id\":${json(id)},\"kind\":${json(kind)}}"
        lines += line
        appendCoverageLine(line)
    }
}

/**
 * The content of a Stapel UI test: test tags on (`LocalStapelTestTags`), [ui]'s analytics bound as
 * `LocalStapelAnalytics` (so [StapelUi.act] sees each record and the element it came from), and the canon
 * strict ([CanonViolations.strict]: a reserved or free-text prop, a value outside its declared set, a
 * malformed key throws instead of being logged).
 */
@Composable
public fun StapelTestContent(ui: StapelUi, content: @Composable () -> Unit) {
    remember(ui) { CanonViolations.strict = true }
    CompositionLocalProvider(LocalStapelTestTags provides true, LocalStapelAnalytics provides ui.bound, content = content)
}

/**
 * `setContent { StapelTestContent(ui) { content() } }` for a new [StapelUi] of this test, returned: act and
 * see through it (`val ui = setStapelContent { … }; ui.act(Events.Saved)`).
 */
@OptIn(ExperimentalTestApi::class)
public fun ComposeUiTest.setStapelContent(analytics: RecordingAnalytics = RecordingAnalytics(), content: @Composable () -> Unit): StapelUi {
    val ui = StapelUi(this, analytics)
    setContent { StapelTestContent(ui, content) }
    return ui
}

/** The tag [tracking] (optionally for the instance [key]) gives its element: `<name>` or `<name>#<key>`. */
public fun tagOf(tracking: Tracking, key: String? = null): String {
    val id = checkNotNull(tracking.id) { "$tracking has no identity: declare a mark (Untracked(mark, reason), FlowStep(flowId, mark))" }
    if (key == null) return id
    return when (tracking) {
        is StapelEvent -> tracking.at(key).id
        is TrackedEvent -> tracking.at(key).id
        is Mark -> tracking.at(key).id
        else -> error("$tracking: a key needs an event or a mark")
    }
}

/** Matches the element [tracking] identifies (for the instance [key]). */
public fun hasInteraction(tracking: Tracking, key: String? = null): SemanticsMatcher = hasTestTag(tagOf(tracking, key))

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.single(tag: String): SemanticsNodeInteraction {
    waitForIdle()
    val nodes = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
    check(nodes.isNotEmpty()) { "no element is tagged $tag (are test tags on? use setStapelContent)" }
    check(nodes.size == 1) { "$tag tags ${nodes.size} elements; give each instance a key (.at(key)): ${nodes.joinToString(" | ") { it.path() }}" }
    return onNode(hasTestTag(tag), useUnmergedTree = true)
}

/** The node's ancestry, root first: `#id[tag]` per level. */
private fun SemanticsNode.path(): String = generateSequence(this) { it.parent }.toList().asReversed()
    .joinToString(" > ") { n -> "#${n.id}" + (n.config.getOrNull(SemanticsProperties.TestTag)?.let { "[$it]" } ?: "") }

private fun json(s: String): String = buildString {
    append('"')
    for (c in s) when {
        c == '"' || c == '\\' -> append('\\').append(c)
        c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
        else -> append(c)
    }
    append('"')
}

/** Appends one line to the coverage file where the platform has one. */
internal expect fun appendCoverageLine(line: String)
