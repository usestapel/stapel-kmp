package stapel.permissions

import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/**
 * One entry point that needs a permission: "record a voice message", "notify me about answers after I
 * asked a question". Each scenario has its own texts, icon, cooldowns and refusal evolution; there is
 * no cooldown shared between scenarios.
 *
 * @property id stable, lower case (`[a-z0-9._-]`); the persisted state is kept per id.
 * @property kind what it asks for.
 * @property purpose essential (the person tapped a feature that cannot work without it) or
 *   opportunistic (a nudge after an event). The key distinction: see [ScenarioPurpose].
 * @property texts string keys of the prompt's three steps; defaults per kind.
 * @property icon the icon id the prompt shows (a `stapel-ui` icon id); defaults to the kind's id.
 * @property cooldowns how long each step waits before it is shown again (opportunistic only).
 * @property maxAsks the most times the ask step is shown for an opportunistic scenario; null = no cap.
 * @property explain false: no own prompt before the system's (the system prompt is asked directly);
 *   the refusal steps are still shown.
 */
public class PermissionScenario(
    public val id: String,
    public val kind: PermissionKind,
    public val purpose: ScenarioPurpose,
    public val texts: PromptTexts = PromptTexts.forKind(kind),
    public val icon: String = kind.id,
    public val cooldowns: PromptCooldowns = PromptCooldowns(),
    public val maxAsks: Int? = null,
    public val explain: Boolean = true,
) {
    init {
        require(PermissionKind.ID.matches(id)) { "scenario id '$id' must match ${PermissionKind.ID.pattern}" }
        require(maxAsks == null || maxAsks > 0) { "scenario '$id': maxAsks must be positive, got $maxAsks" }
    }

    /** Debug form. */
    override fun toString(): String = "PermissionScenario($id, $kind, $purpose)"
}

/** Why a scenario asks: decides whether cooldowns, caps and "don't show again" apply. */
public enum class ScenarioPurpose {
    /**
     * The person tapped something that cannot work without the permission (the microphone button).
     * Never suppressed by a cooldown, a cap or "don't show again": the person asked. A refusal shows
     * the soft refusal step every time (open the settings, or not now), with no evolution.
     */
    Essential,

    /**
     * A nudge after an event (a question was published, a message sent). Its own cooldown per step,
     * the first trigger shows at once, a refusal evolves soft → destructive with "don't show again".
     */
    Opportunistic,
}

/** The three prompts of the layer. */
public enum class PromptStep {
    /** Our prompt, then the system dialog: rationale, "continue" / "not now". */
    Ask,

    /** The first time after a refusal: the rationale and "open settings" / "not now". */
    DeniedSoft,

    /** Later refusals of an opportunistic scenario: "open settings" / "don't show again". */
    DeniedDestructive,

    ;

    /** Lower-case wire name (`ask`, `denied_soft`, `denied_destructive`): string keys and persisted state. */
    public val wire: String
        get() = when (this) {
            Ask -> "ask"
            DeniedSoft -> "denied_soft"
            DeniedDestructive -> "denied_destructive"
        }
}

/**
 * String keys of one step's prompt (the UI looks them up in the app's strings).
 *
 * @property title the heading.
 * @property rationale why the app asks, in this scenario.
 * @property primary the main button (continue to the system prompt / open settings).
 * @property secondary the other button (not now / don't show again).
 */
public data class StepTexts(
    val title: String,
    val rationale: String,
    val primary: String,
    val secondary: String,
)

/**
 * String keys of the three steps.
 *
 * @property ask the step before the system prompt.
 * @property deniedSoft the first refusal step.
 * @property deniedDestructive the later refusal step with "don't show again".
 */
public data class PromptTexts(
    val ask: StepTexts,
    val deniedSoft: StepTexts,
    val deniedDestructive: StepTexts,
) {
    /** The keys of [step]. */
    public fun of(step: PromptStep): StepTexts = when (step) {
        PromptStep.Ask -> ask
        PromptStep.DeniedSoft -> deniedSoft
        PromptStep.DeniedDestructive -> deniedDestructive
    }

    /** Builders of the default keys. */
    public companion object {
        /** The key prefix of every default text. */
        public const val PREFIX: String = "stapel.permissions"

        /**
         * `stapel.permissions.<prefix>.<step>.<part>` for every step and part (`title`, `rationale`,
         * `primary`, `secondary`). The default string bundle of `stapel-permissions-ui` has them for
         * every predefined kind (see [forKind]); a scenario passes its own [prefix] to override them.
         */
        public fun keys(prefix: String): PromptTexts {
            fun step(step: PromptStep) = "$PREFIX.$prefix.${step.wire}".let {
                StepTexts("$it.title", "$it.rationale", "$it.primary", "$it.secondary")
            }
            return PromptTexts(step(PromptStep.Ask), step(PromptStep.DeniedSoft), step(PromptStep.DeniedDestructive))
        }

        /** The default keys of [kind]: [keys] with the kind's id. */
        public fun forKind(kind: PermissionKind): PromptTexts = keys(kind.id)
    }
}

/**
 * How long each step of an opportunistic scenario waits after it was last shown. Defaults: 24 hours
 * each (owner's ruling), overridable per scenario.
 *
 * @property ask after the ask step was shown.
 * @property deniedSoft after a refusal step was shown, before the soft one may show again (it shows once).
 * @property deniedDestructive after a refusal step was shown, before the destructive one may show.
 */
public data class PromptCooldowns(
    val ask: Duration = DEFAULT_COOLDOWN,
    val deniedSoft: Duration = DEFAULT_COOLDOWN,
    val deniedDestructive: Duration = DEFAULT_COOLDOWN,
) {
    /** The cooldown of [step]. */
    public fun of(step: PromptStep): Duration = when (step) {
        PromptStep.Ask -> ask
        PromptStep.DeniedSoft -> deniedSoft
        PromptStep.DeniedDestructive -> deniedDestructive
    }

    /** The default. */
    public companion object {
        /** 24 hours: every cooldown's default. */
        public val DEFAULT_COOLDOWN: Duration = 24.hours
    }
}
