package stapel.permissions.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import stapel.permissions.PermissionScenario
import stapel.permissions.Permissions
import stapel.permissions.PromptChoice
import stapel.permissions.PromptStep
import stapel.ui.DialogSurface
import stapel.ui.StapelDialog
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.DialogActionsLayout
import stapel.ui.skin.DialogHeaderAlignment
import stapel.ui.skin.DialogIcon

/** Test tags of the prompt. */
public object PermissionPromptTags {
    /** The dialog pane. */
    public const val PROMPT: String = "stapel.permissions.prompt"

    /** The main button (continue / open settings). */
    public const val PRIMARY: String = "stapel.permissions.primary"

    /** The other button (not now / don't show again). */
    public const val SECONDARY: String = "stapel.permissions.secondary"

    /** The kind's icon. */
    public const val ICON: String = "stapel.permissions.icon"
}

/**
 * Draws the prompt [permissions] has due, through the skin's Dialog slot (a bottom sheet on a phone, a
 * centred modal otherwise). Place it once near the app root, inside the theme: while it is composed,
 * [Permissions.request] can show its own prompts (without it, opportunistic prompts are suppressed and
 * essential ones go straight to the system).
 */
@Composable
public fun StapelPermissionsHost(permissions: Permissions) {
    DisposableEffect(permissions) {
        val host = permissions.attachHost()
        onDispose { host.close() }
    }
    val prompt by permissions.prompt.collectAsState()
    prompt?.let { current -> PermissionPromptDialog(current.scenario, current.step, onChoice = current::answer) }
}

/**
 * Holds [permissions]' prompts back while [active] (a snackbar or toast on screen): a prompt that becomes
 * due waits until it is gone instead of stacking on it.
 */
@Composable
public fun HoldPermissionPrompts(permissions: Permissions, active: Boolean) {
    DisposableEffect(permissions, active) {
        val hold = if (active) permissions.hold() else null
        onDispose { hold?.close() }
    }
}

/**
 * The prompt itself, stateless, in the Dialog slot's own parts: [scenario]'s icon in the hero, its title
 * as the dialog's title (centred), the rationale as the content, the step's two buttons as the slot's
 * actions (the main one first) — stacked full width on a phone's sheet, a row at the end in a modal.
 * [onChoice] receives [PromptChoice.Primary], [PromptChoice.Secondary] or, for the dismiss affordance,
 * back and an outside tap, [PromptChoice.Dismiss].
 */
@Composable
public fun PermissionPromptDialog(
    scenario: PermissionScenario,
    step: PromptStep,
    onChoice: (PromptChoice) -> Unit,
) {
    val title = promptText(scenario, step, Part.Title)
    val rationale = promptText(scenario, step, Part.Rationale)
    val primary = promptText(scenario, step, Part.Primary)
    val secondary = promptText(scenario, step, Part.Secondary)
    val destructive = step == PromptStep.DeniedDestructive
    val sheet = StapelTheme.layout.dialogSurface == DialogSurface.Sheet
    val secondaryVariant = if (destructive) ButtonVariant.Text else ButtonVariant.Secondary
    StapelDialog(
        onDismiss = { onChoice(PromptChoice.Dismiss) },
        title = title,
        testTag = PermissionPromptTags.PROMPT,
        scrollContent = true,
        icon = DialogIcon(promptIcon(scenario.icon), testTag = PermissionPromptTags.ICON),
        headerAlignment = DialogHeaderAlignment.Center,
        actions = listOf(
            ButtonSpec(primary, { onChoice(PromptChoice.Primary) }, testTag = PermissionPromptTags.PRIMARY, event = answered(scenario, step, "primary")),
            ButtonSpec(
                secondary, { onChoice(PromptChoice.Secondary) }, variant = secondaryVariant, testTag = PermissionPromptTags.SECONDARY,
                event = answered(scenario, step, "secondary"),
            ),
        ),
        actionsLayout = if (sheet) DialogActionsLayout.Stacked else DialogActionsLayout.End,
    ) {
        StapelText(rationale, color = StapelTheme.colors.textMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

private fun answered(scenario: PermissionScenario, step: PromptStep, choice: String) = PermissionsUiEvents.PromptAnswered.with(
    "scenario" to scenario.id,
    "kind" to scenario.kind.id,
    "step" to when (step) {
        PromptStep.Ask -> "ask"
        PromptStep.DeniedSoft -> "denied_soft"
        PromptStep.DeniedDestructive -> "denied_destructive"
    },
    "choice" to choice,
)
