package stapel.permissions

import kotlin.time.Instant

/** What the layer does for a scenario now ([decide]). */
public sealed interface PermissionDecision {
    /**
     * Show our prompt.
     *
     * @property step which one.
     */
    public data class Show(val step: PromptStep) : PermissionDecision

    /** Ask the system directly, with no own prompt before it ([PermissionScenario.explain] false, provisional notifications). */
    public data object AskSystem : PermissionDecision

    /** Nothing to ask: the permission allows use. */
    public data object Proceed : PermissionDecision

    /**
     * Show nothing now.
     *
     * @property reason why.
     */
    public data class Suppressed(val reason: SuppressReason) : PermissionDecision
}

/** Why nothing was shown. */
public sealed interface SuppressReason {
    /**
     * The step was shown less than its cooldown ago.
     *
     * @property step the step that is cooling down.
     * @property until when it may show again.
     */
    public data class Cooldown(val step: PromptStep, val until: Instant) : SuppressReason

    /** The person chose "don't show again" for this scenario. */
    public data object Never : SuppressReason

    /** The ask step reached [PermissionScenario.maxAsks]. */
    public data object MaxAsks : SuppressReason

    /** A policy blocks the permission ([PermissionStatus.Restricted]): nothing the person can change. */
    public data object Restricted : SuppressReason

    /**
     * The app lacks a declaration the system requires ([PermissionStatus.Misconfigured]).
     *
     * @property missing the keys or manifest permissions to add.
     */
    public data class Misconfigured(val missing: List<String>) : SuppressReason

    /** A nudge came while another prompt was on screen or waiting: nudges never stack. */
    public data object Busy : SuppressReason

    /**
     * The system did not say where the permission stands ([PermissionStatus.Unknown]). The scenario's record is
     * untouched, so the next request asks at once.
     */
    public data object NoAnswer : SuppressReason

    /** No `StapelPermissionsHost` is on screen to draw an opportunistic prompt. */
    public data object NoHost : SuppressReason
}

/**
 * The decision machine: pure, no clock, no storage. Every cell of its table is a test
 * (`DecisionTableTest`); MODULE.md has the table.
 *
 * - [PermissionStatus.Granted] / [PermissionStatus.Unsupported] → [PermissionDecision.Proceed].
 * - [PermissionStatus.Misconfigured] / [PermissionStatus.Restricted] → suppressed with that reason.
 * - [PermissionStatus.Unknown] → suppressed as [SuppressReason.NoAnswer], whatever the purpose.
 * - [PermissionStatus.CanAsk]: essential → [PromptStep.Ask] (or [PermissionDecision.AskSystem] without
 *   an explanation); opportunistic → the same unless "never", the ask cap, or the ask step's own
 *   cooldown since it was last shown. Never shown = shown at once.
 * - [PermissionStatus.Denied]: essential → [PromptStep.DeniedSoft], always; opportunistic → soft the
 *   first time, destructive after, each waiting its cooldown since the last refusal step was shown
 *   (ignored when [afterRefusal]: the refusal step that continues a system refusal in the same
 *   request), never after "never".
 *
 * @param record the scenario's record (already [reconcile]d with [status]).
 * @param afterRefusal the system refused in this very request; the refusal step continues it.
 */
public fun decide(
    scenario: PermissionScenario,
    status: PermissionStatus,
    record: ScenarioRecord,
    now: Instant,
    afterRefusal: Boolean = false,
): PermissionDecision {
    val opportunistic = scenario.purpose == ScenarioPurpose.Opportunistic
    return when (status) {
        is PermissionStatus.Granted, is PermissionStatus.Unsupported -> PermissionDecision.Proceed
        is PermissionStatus.Misconfigured -> PermissionDecision.Suppressed(SuppressReason.Misconfigured(status.missing))
        PermissionStatus.Restricted -> PermissionDecision.Suppressed(SuppressReason.Restricted)
        PermissionStatus.Unknown -> PermissionDecision.Suppressed(SuppressReason.NoAnswer)
        PermissionStatus.CanAsk -> {
            val ask = if (scenario.explain && scenario.kind.id != PermissionKind.NOTIFICATIONS_PROVISIONAL_ID) {
                PermissionDecision.Show(PromptStep.Ask)
            } else {
                PermissionDecision.AskSystem
            }
            if (!opportunistic) return ask
            if (record.never) return PermissionDecision.Suppressed(SuppressReason.Never)
            val cap = scenario.maxAsks
            if (cap != null && record.asks >= cap) return PermissionDecision.Suppressed(SuppressReason.MaxAsks)
            cooling(PromptStep.Ask, record.lastShown[PromptStep.Ask], scenario, now)?.let { return it }
            ask
        }
        PermissionStatus.Denied -> {
            if (!opportunistic) return PermissionDecision.Show(PromptStep.DeniedSoft)
            if (record.never) return PermissionDecision.Suppressed(SuppressReason.Never)
            val step = if (record.deniedShown == 0) PromptStep.DeniedSoft else PromptStep.DeniedDestructive
            if (!afterRefusal) cooling(step, record.lastDeniedShown, scenario, now)?.let { return it }
            PermissionDecision.Show(step)
        }
    }
}

private fun cooling(step: PromptStep, last: Instant?, scenario: PermissionScenario, now: Instant): PermissionDecision? {
    if (last == null) return null
    val until = last + scenario.cooldowns.of(step)
    return if (now < until) PermissionDecision.Suppressed(SuppressReason.Cooldown(step, until)) else null
}

/**
 * A permission that allows use again (granted in the system settings, outside the layer) ends the
 * refusal evolution: the next refusal starts soft, "never" is forgotten. Ask counts are kept.
 */
public fun reconcile(record: ScenarioRecord, status: PermissionStatus): ScenarioRecord {
    if (!status.allowsUse) return record
    if (record.deniedShown == 0 && !record.never && record.lastDeniedShown == null) return record
    return record.copy(
        deniedShown = 0,
        never = false,
        lastShown = record.lastShown - PromptStep.DeniedSoft - PromptStep.DeniedDestructive,
    )
}
