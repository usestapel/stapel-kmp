package stapel.search.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.stapelFocusRing
import stapel.ui.stapelString
import stapel.ui.tracked

/**
 * A button that looks like the search field and opens the page to type a search on ([SearchStart]): there is one place
 * to type, whatever page a person comes from. Records [SearchUiEvents.FieldOpened].
 *
 * @param text what is searched for now, empty for nothing.
 * @param testTag the button's tag.
 */
@Composable
public fun SearchFieldButton(onClick: () -> Unit, modifier: Modifier = Modifier, text: String = "", testTag: String = SearchTestTags.FIELD_BUTTON) {
    val colors = StapelTheme.colors
    val shape = StapelTheme.shapes.full
    val interaction = remember { MutableInteractionSource() }
    val label = stapelString(SearchStrings.Field)
    Row(
        modifier.fillMaxWidth().heightIn(min = FieldHeight).clip(shape).background(colors.surfaceSunken, shape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = tracked(SearchUiEvents.FieldOpened, onClick))
            .stapelFocusRing(interaction, shape)
            .semantics {
                contentDescription = label
                if (text.isNotEmpty()) stateDescription = text
            }
            .testTag(testTag)
            .padding(horizontal = StapelTheme.spacing.s3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StapelIconView(StapelIconIds.Search, null, size = 20.dp, tint = colors.textMuted)
        StapelText(
            text.ifEmpty { stapelString(SearchStrings.Placeholder) },
            Modifier.weight(1f).padding(start = StapelTheme.spacing.s3).clearAndSetSemantics { },
            style = StapelTheme.type.body, color = if (text.isEmpty()) colors.textSubtle else colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
