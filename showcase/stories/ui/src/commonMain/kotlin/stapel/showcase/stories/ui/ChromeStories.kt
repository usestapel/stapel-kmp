package stapel.showcase.stories.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import stapel.showcase.Story
import stapel.showcase.StoryKind
import stapel.showcase.StoryState
import stapel.ui.StapelIconIds
import stapel.ui.StapelListItem
import stapel.ui.StapelPage
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.skin.AvatarSize
import stapel.ui.skin.AvatarSpec
import stapel.ui.skin.IconButtonSpec

/**
 * A page drawing its own bar over scrolled content: docked under Material 3 and Foundation, floating
 * glass buttons and a title pill under the glass skin (the content passes under them).
 */
internal val pageChromeStory = Story(
    "page.bar_over_content", "Page bar over scrolled content", "Composites", StoryKind.Screen,
    description = "A page with its own bar (back, avatar, title, status line, an action) over content that " +
        "scrolls under it. Docked skins draw a row above the content; the glass skin floats round buttons and " +
        "a title pill over it.",
    states = listOf(StoryState.Default, StoryState("wide", "Wide window", width = 1024.dp)),
    skins = setOf("Glass"),
) {
    StapelPage(
        title = "Ada Lovelace",
        subtitle = "online",
        avatar = AvatarSpec("AL", "Ada Lovelace", AvatarSize.Medium),
        navigation = IconButtonSpec(StapelIconIds.ArrowBack, "Back", { event("back") }),
        actions = listOf(IconButtonSpec(StapelIconIds.More, "More", { event("more") })),
    ) {
        val colors = StapelTheme.colors
        // A coloured band at the top: what a floating bar lies over.
        Box(Modifier.fillMaxWidth().height(120.dp).background(colors.brand))
        StapelText("Analytical engine notes", style = StapelTheme.type.heading)
        for (i in 1..8) StapelListItem("Note $i", supporting = "Bernoulli numbers, step $i", onClick = { event("note $i") })
    }
}
