package stapel.permissions

import kotlin.time.Instant

/**
 * What one scenario remembers.
 *
 * @property lastShown when each step was last shown.
 * @property asks how many times the ask step was shown (for [PermissionScenario.maxAsks]).
 * @property deniedShown how many times a refusal step was shown (0 → soft next, more → destructive).
 * @property never the person chose "don't show again" (this scenario only).
 */
public data class ScenarioRecord(
    val lastShown: Map<PromptStep, Instant> = emptyMap(),
    val asks: Int = 0,
    val deniedShown: Int = 0,
    val never: Boolean = false,
) {
    /** The latest of the refusal steps' [lastShown], or null. */
    public val lastDeniedShown: Instant?
        get() = listOfNotNull(lastShown[PromptStep.DeniedSoft], lastShown[PromptStep.DeniedDestructive]).maxOrNull()

    /** This record after [step] was shown [at]. */
    public fun shown(step: PromptStep, at: Instant): ScenarioRecord = copy(
        lastShown = lastShown + (step to at),
        asks = if (step == PromptStep.Ask) asks + 1 else asks,
        deniedShown = if (step == PromptStep.Ask) deniedShown else deniedShown + 1,
    )
}

/**
 * The persisted half of the layer: per scenario its [ScenarioRecord], per kind the system's last
 * refusal ([SystemAnswer]; what tells "never asked" from "refused for good" on Android).
 *
 * @property scenarios records by scenario id.
 * @property answers the system's last refusal by kind id; absent = never asked, or granted since.
 */
public data class PermissionPromptState(
    val scenarios: Map<String, ScenarioRecord> = emptyMap(),
    val answers: Map<String, SystemAnswer> = emptyMap(),
) {
    /** The record of [scenario], empty when it was never shown. */
    public fun of(scenario: PermissionScenario): ScenarioRecord = scenarios[scenario.id] ?: ScenarioRecord()

    /** This state with [record] for [scenario]. */
    public fun with(scenario: PermissionScenario, record: ScenarioRecord): PermissionPromptState =
        copy(scenarios = scenarios + (scenario.id to record))

    /** This state with the system's [answer] for [kind]; null forgets it. */
    public fun withAnswer(kind: PermissionKind, answer: SystemAnswer?): PermissionPromptState =
        copy(answers = if (answer == null) answers - kind.id else answers + (kind.id to answer))

    /** The text form the platform stores keep (one line per entry, unknown lines ignored when read). */
    public fun encode(): String = buildString {
        append(FORMAT).append('\n')
        for ((kind, answer) in answers.entries.sortedBy { it.key }.map { it.key to it.value }) {
            append("a ").append(kind).append(' ').append(if (answer == SystemAnswer.Final) "final" else "may").append('\n')
        }
        for ((id, r) in scenarios.entries.sortedBy { it.key }.map { it.key to it.value }) {
            append("s ").append(id)
            for (step in PromptStep.entries) r.lastShown[step]?.let { append(' ').append(step.wire).append('=').append(it.toEpochMilliseconds()) }
            append(" asks=").append(r.asks).append(" denied=").append(r.deniedShown).append(" never=").append(if (r.never) 1 else 0)
            append('\n')
        }
    }

    /** The codec. */
    public companion object {
        private const val FORMAT = "stapel.permissions 1"

        /** Reads [encode]'s form; anything unreadable (another format, a damaged line) is skipped, never thrown. */
        public fun decode(text: String?): PermissionPromptState {
            if (text.isNullOrBlank()) return PermissionPromptState()
            val lines = text.lines()
            if (lines.firstOrNull()?.trim() != FORMAT) return PermissionPromptState()
            val answers = mutableMapOf<String, SystemAnswer>()
            val scenarios = mutableMapOf<String, ScenarioRecord>()
            for (line in lines.drop(1)) {
                val parts = line.trim().split(' ').filter { it.isNotEmpty() }
                when (parts.firstOrNull()) {
                    "a" -> if (parts.size == 3 && PermissionKind.ID.matches(parts[1])) {
                        when (parts[2]) {
                            "final" -> answers[parts[1]] = SystemAnswer.Final
                            "may" -> answers[parts[1]] = SystemAnswer.MayAskAgain
                        }
                    }
                    "s" -> if (parts.size >= 2 && PermissionKind.ID.matches(parts[1])) {
                        scenarios[parts[1]] = record(parts.drop(2))
                    }
                }
            }
            return PermissionPromptState(scenarios, answers)
        }

        private fun record(fields: List<String>): ScenarioRecord {
            var record = ScenarioRecord()
            for (field in fields) {
                val key = field.substringBefore('=', "")
                val value = field.substringAfter('=', "")
                val step = PromptStep.entries.firstOrNull { it.wire == key }
                when {
                    step != null -> value.toLongOrNull()?.let {
                        record = record.copy(lastShown = record.lastShown + (step to Instant.fromEpochMilliseconds(it)))
                    }
                    key == "asks" -> value.toIntOrNull()?.let { record = record.copy(asks = it.coerceAtLeast(0)) }
                    key == "denied" -> value.toIntOrNull()?.let { record = record.copy(deniedShown = it.coerceAtLeast(0)) }
                    key == "never" -> record = record.copy(never = value == "1")
                }
            }
            return record
        }
    }
}

/** Where [PermissionPromptState] lives: one small record per installation. */
public interface PermissionPromptStore {
    /** The stored state, or an empty one. */
    public suspend fun load(): PermissionPromptState

    /** Replaces the state. */
    public suspend fun save(state: PermissionPromptState)
}

/** A [PermissionPromptStore] in memory: tests, and platforms where nothing needs to persist. */
public class InMemoryPermissionPromptStore(initial: PermissionPromptState = PermissionPromptState()) : PermissionPromptStore {
    /** The current state. */
    public var state: PermissionPromptState = initial
        private set

    override suspend fun load(): PermissionPromptState = state

    override suspend fun save(state: PermissionPromptState) {
        this.state = state
    }
}
