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
import stapel.runtime.StapelEvent
import stapel.runtime.TrackedEvent
import stapel.runtime.Tracking
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelTestTags

/**
 * The content of a Stapel UI test: test tags on (`LocalStapelTestTags`) and [analytics] bound as
 * `LocalStapelAnalytics`, so [act] can assert what an interaction recorded. One per test at a time: the
 * last composed one is what [act] reads.
 */
@Composable
public fun StapelTestContent(analytics: RecordingAnalytics = remember { RecordingAnalytics() }, content: @Composable () -> Unit) {
    remember(analytics) { StapelUiTestState.analytics = analytics }
    CompositionLocalProvider(LocalStapelTestTags provides true, LocalStapelAnalytics provides analytics, content = content)
}

/** `setContent { StapelTestContent { content() } }`. */
@OptIn(ExperimentalTestApi::class)
public fun ComposeUiTest.setStapelContent(content: @Composable () -> Unit) {
    setContent { StapelTestContent(content = content) }
}

/** The analytics the last [StapelTestContent] bound (throws when none was composed). */
@OptIn(ExperimentalTestApi::class)
@Suppress("UnusedReceiverParameter")
public val ComposeUiTest.recordedAnalytics: RecordingAnalytics
    get() = checkNotNull(StapelUiTestState.analytics) { "no StapelTestContent was composed: use setStapelContent { }" }

/** The tag [tracking] (optionally for the instance [key]) gives its element: `<name>` or `<name>#<key>`. */
public fun tagOf(tracking: Tracking, key: String? = null): String {
    val id = checkNotNull(tracking.id) { "$tracking has no identity: declare a mark (Untracked(mark, reason), FlowStep(flowId, mark))" }
    if (key == null) return id
    return when (tracking) {
        is StapelEvent -> tracking.at(key).id
        is TrackedEvent -> tracking.at(key).id
        is stapel.runtime.Mark -> tracking.at(key).id
        else -> error("$tracking: a key needs an event or a mark")
    }
}

/** Matches the element [tracking] identifies (for the instance [key]). */
public fun hasInteraction(tracking: Tracking, key: String? = null): SemanticsMatcher = hasTestTag(tagOf(tracking, key))

/**
 * Acts on the element [event] identifies (for the instance [key]) with [action] (a click by default),
 * then asserts the interaction recorded exactly one `track` of that event in the analytics
 * [StapelTestContent] bound; a mark, a flow step or an opt-out must record nothing. Fails when no element,
 * or (for a keyless identity) more than one element, carries the tag — naming both paths. Appends a
 * coverage line inside [runScenario].
 */
@OptIn(ExperimentalTestApi::class)
public fun ComposeUiTest.act(
    event: Tracking,
    key: String? = null,
    action: SemanticsNodeInteraction.() -> Unit = { performClick() },
): SemanticsNodeInteraction {
    val tag = tagOf(event, key)
    val node = single(tag)
    val analytics = recordedAnalytics
    val name = (event as? StapelEvent)?.name ?: (event as? TrackedEvent)?.event?.name
    val before = analytics.tracked.count { it == name }
    node.action()
    waitForIdle()
    val recorded = analytics.calls.filter { it.name == name }.drop(before)
    if (name != null) {
        check(recorded.size == 1) { "act($tag): expected exactly one record of $name, got ${recorded.size}" }
        recorded.single().props.forEach { (prop, value) ->
            check(value.length <= 64 && value.none { it.isWhitespace() }) { "act($tag): prop $prop holds text (pii rejected $name)" }
        }
    }
    Coverage.add(tag, event)
    return node
}

/** Asserts the element [mark] (or any identity) identifies (for the instance [key]) exists, once; appends a coverage line inside [runScenario]. */
@OptIn(ExperimentalTestApi::class)
public fun ComposeUiTest.see(mark: Tracking, key: String? = null): SemanticsNodeInteraction {
    val tag = tagOf(mark, key)
    val node = single(tag)
    Coverage.add(tag, mark)
    return node
}

/**
 * Runs [block] as scenario [id] (and [variant]): every [act] and [see] inside appends a JSON line
 * `{"scenario","variant","id","kind"}` (`kind`: `event` for a recording event, `mark` otherwise — the web's
 * line) to the file named by the system property
 * `stapel.uicanon.coverage` (default `build/ui-canon/coverage.jsonl`) where the platform has a file
 * system (JVM, Android host tests); iOS and the browser keep the lines in [scenarioLines] only.
 */
public fun <T> runScenario(id: String, variant: String? = null, block: () -> T): T {
    require(id.isNotBlank()) { "a scenario needs an id" }
    val previous = Coverage.current
    Coverage.current = id to variant
    try {
        return block()
    } finally {
        Coverage.current = previous
    }
}

/** Every coverage line written in this process, oldest first. */
public val scenarioLines: List<String> get() = Coverage.lines.toList()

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

internal object StapelUiTestState {
    var analytics: RecordingAnalytics? = null
}

internal object Coverage {
    var current: Pair<String, String?>? = null
    val lines = mutableListOf<String>()

    fun add(id: String, tracking: Tracking) {
        val (scenario, variant) = current ?: return
        val kind = if (tracking is StapelEvent || tracking is TrackedEvent) "event" else "mark"
        val line = "{\"scenario\":${json(scenario)},\"variant\":${variant?.let(::json) ?: "null"},\"id\":${json(id)},\"kind\":${json(kind)}}"
        lines += line
        appendCoverageLine(line)
    }

    private fun json(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' || c == '\\' -> append('\\').append(c)
            c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> append(c)
        }
        append('"')
    }
}

/** Appends one line to the coverage file where the platform has one. */
internal expect fun appendCoverageLine(line: String)
