package stapel.search.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import stapel.i18n.CoreUiStrings
import stapel.ui.StapelIcon
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.stapelString
import stapel.ui.stapelFocusRing

/** One line, and as tall as a finger needs. */
internal val FieldHeight = 44.dp

/** The field of a compact [SearchBox]: a pill of one line, the button to the search at its start, the one that clears it at its end. */
@Composable
internal fun CompactField(field: TextFieldState, submit: () -> Unit, modifier: Modifier = Modifier) {
    val colors = StapelTheme.colors
    val body = StapelTheme.type.body
    val shape = StapelTheme.shapes.full
    val label = stapelString(SearchStrings.Field)
    val interaction = remember { MutableInteractionSource() }
    BasicTextField(
        state = field,
        modifier = modifier.fillMaxWidth().heightIn(min = FieldHeight).semantics { contentDescription = label }.testTag(SearchTestTags.FIELD),
        textStyle = body.copy(color = colors.text),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        onKeyboardAction = { submit() },
        lineLimits = TextFieldLineLimits.SingleLine,
        interactionSource = interaction,
        cursorBrush = SolidColor(colors.brand),
        decorator = { inner ->
            Row(
                Modifier.heightIn(min = FieldHeight).background(colors.surfaceSunken, shape).stapelFocusRing(interaction, shape),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FieldButton(StapelIconIds.Search, stapelString(SearchStrings.Submit), SearchTestTags.SUBMIT, submit)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (field.text.isEmpty()) {
                        StapelText(
                            stapelString(SearchStrings.Placeholder), Modifier.clearAndSetSemantics { },
                            style = body, color = colors.textSubtle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
                if (field.text.isNotEmpty()) {
                    @Suppress("StapelUntrackedInteraction") // Emptying the field chooses nothing.
                    FieldButton(StapelIconIds.Close, stapelString(CoreUiStrings.Clear), SearchTestTags.CLEAR) { field.clearText() }
                }
            }
        },
    )
}

/** A quiet button inside the field: the skin's own icon button has a ground that would stand out here. [onClick] records itself. */
@Composable
private fun FieldButton(icon: StapelIcon, name: String, testTag: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier.size(FieldHeight).clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .stapelFocusRing(interaction, CircleShape)
            .semantics { contentDescription = name }
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) { StapelIconView(icon, null, size = 20.dp, tint = StapelTheme.colors.textMuted) }
}
