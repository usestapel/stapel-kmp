package stapel.permissions.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import stapel.permissions.PermissionPrompt
import stapel.permissions.PermissionScenario
import stapel.permissions.Permissions
import stapel.permissions.PromptChoice
import stapel.permissions.PromptStep
import stapel.ui.skin.ButtonVariant
import stapel.ui.DialogSurface
import stapel.ui.StapelButton
import stapel.ui.StapelDialog
import stapel.ui.StapelIcon
import stapel.ui.StapelIconSet
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.stapelIconVector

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
 *
 * @param icons where the scenario's icon id is looked up after the theme's own set; [PermissionIcons] by default.
 */
@Composable
public fun StapelPermissionsHost(permissions: Permissions, icons: StapelIconSet = PermissionIcons) {
    DisposableEffect(permissions) {
        val host = permissions.attachHost()
        onDispose { host.close() }
    }
    val prompt by permissions.prompt.collectAsState()
    prompt?.let { current -> PermissionPromptDialog(current.scenario, current.step, onChoice = current::answer, icons = icons) }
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
 * The prompt itself, stateless: [scenario]'s icon, title and rationale for [step] and the step's two
 * buttons. A phone's sheet stacks full-width buttons (main first); a modal puts them in the footer row.
 * [onChoice] receives [PromptChoice.Primary], [PromptChoice.Secondary] or, for the dismiss affordance,
 * back and an outside tap, [PromptChoice.Dismiss].
 */
@Composable
public fun PermissionPromptDialog(
    scenario: PermissionScenario,
    step: PromptStep,
    onChoice: (PromptChoice) -> Unit,
    icons: StapelIconSet = PermissionIcons,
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
        accessibleName = title,
        testTag = PermissionPromptTags.PROMPT,
        footer = if (sheet) {
            null
        } else {
            {
                StapelButton(secondary, { onChoice(PromptChoice.Secondary) }, variant = secondaryVariant, testTag = PermissionPromptTags.SECONDARY)
                StapelButton(primary, { onChoice(PromptChoice.Primary) }, testTag = PermissionPromptTags.PRIMARY)
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3),
        ) {
            PromptIcon(scenario.icon, icons)
            StapelText(
                title,
                style = StapelTheme.type.title,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            StapelText(rationale, color = StapelTheme.colors.textMuted, textAlign = TextAlign.Center)
            if (sheet) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = StapelTheme.spacing.s2),
                    verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2),
                ) {
                    StapelButton(primary, { onChoice(PromptChoice.Primary) }, fillWidth = true, testTag = PermissionPromptTags.PRIMARY)
                    StapelButton(secondary, { onChoice(PromptChoice.Secondary) }, variant = secondaryVariant, fillWidth = true, testTag = PermissionPromptTags.SECONDARY)
                }
            }
        }
    }
}

/** The scenario's icon (decorative: the title says what it is about) on a soft brand disc. */
@Composable
private fun PromptIcon(id: String, icons: StapelIconSet) {
    val vector = StapelTheme.icons.resolve(id) ?: icons.resolve(id) ?: icons.resolve(GENERIC) ?: stapelIconVector(StapelIcon(id))
    val colors = StapelTheme.colors
    Box(
        modifier = Modifier.size(64.dp).background(colors.brandSubtle, StapelTheme.shapes.full).testTag(PermissionPromptTags.ICON),
        contentAlignment = Alignment.Center,
    ) {
        Image(rememberVectorPainter(vector), contentDescription = null, modifier = Modifier.size(32.dp), colorFilter = ColorFilter.tint(colors.brand))
    }
}
