package stapel.permissions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration

/** How a [Permissions.request] ended. */
public sealed interface PermissionOutcome {
    /**
     * The feature may go ahead.
     *
     * @property status granted (with any limits) or unsupported.
     */
    public data class Granted(val status: PermissionStatus) : PermissionOutcome

    /**
     * The system refused (or still refuses).
     *
     * @property status the status after the request.
     */
    public data class Denied(val status: PermissionStatus) : PermissionOutcome

    /**
     * The person closed our prompt without going on ("not now", the dismiss affordance, back).
     *
     * @property step the prompt they closed.
     * @property never they chose "don't show again" (this scenario is suppressed from now on).
     */
    public data class Dismissed(val step: PromptStep, val never: Boolean = false) : PermissionOutcome

    /**
     * The person chose to open the system settings. The status is read again on the next request (the
     * app may also re-read it on return to the foreground).
     *
     * @property opened false when the platform could not open them.
     */
    public data class SettingsOpened(val opened: Boolean) : PermissionOutcome

    /**
     * Nothing was shown, or (only [SuppressReason.NoAnswer]) the system went silent after our prompt.
     *
     * @property reason why.
     */
    public data class Suppressed(val reason: SuppressReason) : PermissionOutcome
}

/** True for [PermissionOutcome.Granted]. */
public val PermissionOutcome.granted: Boolean get() = this is PermissionOutcome.Granted

/** What the person did with a prompt. */
public enum class PromptChoice {
    /** The main button: continue to the system prompt, or open the settings. */
    Primary,

    /** The other button: not now, or (destructive step) don't show again. */
    Secondary,

    /** Closed without a button (dismiss affordance, back, outside tap). */
    Dismiss,
}

/**
 * The prompt to draw now (`StapelPermissionsHost` draws it). Answer it once with [answer]; later
 * answers are ignored.
 *
 * @property scenario whose prompt it is (texts, icon).
 * @property step which of the three.
 * @property status the status that led to it.
 */
public class PermissionPrompt(
    public val scenario: PermissionScenario,
    public val step: PromptStep,
    public val status: PermissionStatus,
) {
    private val answered = CompletableDeferred<PromptChoice>()

    /** Records the person's [choice]; the waiting request goes on. */
    public fun answer(choice: PromptChoice) {
        answered.complete(choice)
    }

    internal suspend fun await(): PromptChoice = answered.await()

    /** True when the secondary button is "don't show again" (the destructive step). */
    public val secondaryIsDestructive: Boolean get() = step == PromptStep.DeniedDestructive

    /** Debug form. */
    override fun toString(): String = "PermissionPrompt(${scenario.id}, $step)"
}

/**
 * The layer's controller: what a feature calls. One per app.
 *
 * - [request] — the one line a feature needs before it uses a permission: shows what must be shown
 *   (our prompt, the system prompt, the refusal prompt), returns the outcome.
 * - [nudge] — the same for an opportunistic trigger, but never waits behind another prompt.
 * - [prompt] — the prompt to draw now; `StapelPermissionsHost` (stapel-permissions-ui) draws it.
 * - [hold] — a transient message (a snackbar) holds prompts back until it is gone.
 *
 * One prompt at a time: requests queue in call order; a nudge while a prompt is on screen or queued
 * is [SuppressReason.Busy] at once.
 *
 * @param clock the cooldowns' time (`stapel-runtime`'s clock; a test clock in tests).
 */
public class Permissions(
    /** The system half and the stored state. */
    public val system: SystemPermissions,
    private val clock: Clock,
) {
    /** A controller over [platform] with its state in [store]; [statusTimeout] is [SystemPermissions.statusTimeout]. */
    public constructor(
        platform: PermissionPlatform,
        store: PermissionPromptStore,
        clock: Clock,
        statusTimeout: Duration = SystemPermissions.DEFAULT_STATUS_TIMEOUT,
    ) : this(SystemPermissions(platform, store, statusTimeout), clock)

    private val queue = Mutex()
    private val current = MutableStateFlow<PermissionPrompt?>(null)
    private val holds = MutableStateFlow(0)
    private val hosts = MutableStateFlow(0)

    /** The prompt to draw now, null when none. */
    public val prompt: StateFlow<PermissionPrompt?> = current.asStateFlow()

    /** The status of [kind] now, without prompting; [PermissionStatus.Unknown] when the system does not answer in time. */
    public suspend fun status(kind: PermissionKind): PermissionStatus = system.status(kind)

    /**
     * Shows what [scenario] needs now and returns the outcome; waits its turn behind a prompt on screen. A
     * system that does not say where the permission stands ends it as [SuppressReason.NoAnswer], nothing shown.
     */
    public suspend fun request(scenario: PermissionScenario): PermissionOutcome = queue.withLock { run(scenario) }

    /**
     * An opportunistic trigger ("a message was sent"): as [request], but [SuppressReason.Busy] at once
     * when another prompt is on screen or waiting — nudges never stack.
     */
    public suspend fun nudge(scenario: PermissionScenario): PermissionOutcome {
        if (!queue.tryLock()) return PermissionOutcome.Suppressed(SuppressReason.Busy)
        try {
            return run(scenario)
        } finally {
            queue.unlock()
        }
    }

    /**
     * Holds prompts back while a transient message is on screen: a prompt that is due waits until
     * every hold is closed. Close the handle when the message is gone (a prompt already on screen stays).
     */
    public fun hold(): AutoCloseable = counter(holds)

    /**
     * Registers a host that draws [prompt] (`StapelPermissionsHost` does it). Without one an
     * opportunistic prompt is [SuppressReason.NoHost] and an essential one asks the system directly.
     */
    public fun attachHost(): AutoCloseable = counter(hosts)

    private fun counter(flow: MutableStateFlow<Int>): AutoCloseable {
        flow.update { it + 1 }
        return object : AutoCloseable {
            @Volatile
            private var closed = false

            override fun close() {
                if (closed) return
                closed = true
                flow.update { it - 1 }
            }
        }
    }

    private suspend fun run(scenario: PermissionScenario): PermissionOutcome {
        holds.first { it == 0 }
        val kind = scenario.kind
        var status = system.status(kind)
        var record = system.edit { s -> s.with(scenario, reconcile(s.of(scenario), status)) }.of(scenario)
        var afterRefusal = false
        while (true) {
            val decision = decide(scenario, status, record, clock.now(), afterRefusal)
            val step = when (decision) {
                PermissionDecision.Proceed -> return PermissionOutcome.Granted(status)
                is PermissionDecision.Suppressed ->
                    return if (afterRefusal) PermissionOutcome.Denied(status) else PermissionOutcome.Suppressed(decision.reason)
                PermissionDecision.AskSystem -> {
                    mark(scenario, PromptStep.Ask)
                    return asked(system.request(kind))
                }
                is PermissionDecision.Show -> decision.step
            }
            if (hosts.value == 0) {
                return when {
                    scenario.purpose == ScenarioPurpose.Opportunistic -> PermissionOutcome.Suppressed(SuppressReason.NoHost)
                    step == PromptStep.Ask -> {
                        mark(scenario, PromptStep.Ask)
                        asked(system.request(kind))
                    }
                    else -> PermissionOutcome.Denied(status)
                }
            }
            record = mark(scenario, step)
            val choice = show(PermissionPrompt(scenario, step, status))
            when (step) {
                PromptStep.Ask -> {
                    if (choice != PromptChoice.Primary) return PermissionOutcome.Dismissed(step)
                    val after = system.request(kind)
                    // Refused for good in this very request: the refusal step continues it (no cooldown).
                    if (after != PermissionStatus.Denied || afterRefusal) return asked(after)
                    status = after
                    afterRefusal = true
                }
                PromptStep.DeniedSoft, PromptStep.DeniedDestructive -> return when (choice) {
                    PromptChoice.Primary -> PermissionOutcome.SettingsOpened(system.openSettings(kind))
                    PromptChoice.Secondary -> if (step == PromptStep.DeniedDestructive) {
                        system.edit { s -> s.with(scenario, s.of(scenario).copy(never = true)) }
                        PermissionOutcome.Dismissed(step, never = true)
                    } else {
                        PermissionOutcome.Dismissed(step)
                    }
                    PromptChoice.Dismiss -> PermissionOutcome.Dismissed(step)
                }
            }
        }
    }

    private fun asked(status: PermissionStatus): PermissionOutcome = when {
        status.allowsUse -> PermissionOutcome.Granted(status)
        status == PermissionStatus.Unknown -> PermissionOutcome.Suppressed(SuppressReason.NoAnswer)
        else -> PermissionOutcome.Denied(status)
    }

    private suspend fun mark(scenario: PermissionScenario, step: PromptStep): ScenarioRecord {
        val now = clock.now()
        return system.edit { s -> s.with(scenario, s.of(scenario).shown(step, now)) }.of(scenario)
    }

    private suspend fun show(prompt: PermissionPrompt): PromptChoice {
        current.value = prompt
        try {
            return prompt.await()
        } finally {
            current.compareAndSet(prompt, null)
        }
    }
}
