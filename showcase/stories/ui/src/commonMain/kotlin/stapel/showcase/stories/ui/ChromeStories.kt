@file:Suppress("DEPRECATION") // unmarked Untracked/FlowStep and event-less text fields stay until this code declares marks (UI canon adoption)

package stapel.showcase.stories.ui

import androidx.compose.foundation.background
import stapel.runtime.Untracked
import stapel.runtime.Tracking
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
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
        navigation = IconButtonSpec(StapelIconIds.ArrowBack, "Back", { event("back") }, event = StoryEvent),
        actions = listOf(IconButtonSpec(StapelIconIds.More, "More", { event("more") }, event = StoryEvent)),
    ) {
        val colors = StapelTheme.colors
        // A coloured band at the top: what a floating bar lies over.
        Box(Modifier.fillMaxWidth().height(120.dp).background(colors.brand))
        StapelText("Analytical engine notes", style = StapelTheme.type.heading)
        for (i in 1..8) StapelListItem("Note $i", supporting = "Bernoulli numbers, step $i", onClick = { event("note $i") }, event = StoryEvent)
    }
}

/**
 * A floating bar over content that reaches under the status bar: the chrome's fade keeps the status bar's
 * row the page colour and lets the content show again below it. Docked skins draw a row and no fade.
 */
internal val statusBarScrimStory = Story(
    "page.status_bar_scrim", "Status bar over content", "Composites", StoryKind.Screen,
    description = "A page whose content reaches the top of the window under a 44 dp status bar. A floating " +
        "top bar (glass) draws a fade in the page colour behind the status bar so it stays legible over the " +
        "content; docked skins draw their bar's row there instead.",
    skins = setOf("Glass"),
) {
    StapelPage(
        title = "Analytical engine",
        navigation = IconButtonSpec(StapelIconIds.ArrowBack, "Back", { event("back") }, event = StoryEvent),
        scrollable = false,
        edgeToEdge = true,
        insets = WindowInsets(top = 44.dp),
    ) {
        // Content scrolled to the very top of the window: what a status bar would otherwise lie on.
        Box(Modifier.fillMaxWidth().height(220.dp).background(StapelTheme.colors.brand))
        for (i in 1..3) StapelListItem("Note $i", supporting = "Bernoulli numbers, step $i", onClick = { event("note $i") }, event = StoryEvent)
    }
}

private val StoryEvent: Tracking = Untracked("story")
