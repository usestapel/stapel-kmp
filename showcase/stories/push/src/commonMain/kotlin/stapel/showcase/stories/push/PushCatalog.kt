package stapel.showcase.stories.push

import androidx.compose.ui.unit.dp
import stapel.push.ui.InstallOfferDialog
import stapel.push.ui.TurnOnOfferDialog
import stapel.showcase.CanvasOptions
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryState

private fun state(id: String, title: String, locale: String? = null, wide: Boolean = false) =
    StoryState(id, title, locale = locale, width = if (wide) 1024.dp else null)

private val states = listOf(
    state("default", "Phone (sheet)"),
    state("ru", "Russian", locale = "ru"),
    state("wide", "Wide window (modal)", wide = true),
)

private val canvas = CanvasOptions(padding = 0.dp, height = 640.dp)

private val install = Story(
    "install", "Install the app", "Push offers", StoryKind.Composite,
    description = "Where the browser can install the web app (an Android tab by default), after the first meaningful action: " +
        "install opens the browser's dialog; not now keeps it quiet for 7 days; don't ask again, for good.",
    states = states,
    canvas = canvas,
    snippet = "StapelPushOfferHost(koinInject<PushOffers>())",
) {
    InstallOfferDialog(manual = false, onChoice = { event(it.name.lowercase()) })
}

private val installManual = Story(
    "install_manual", "Add to Home Screen (iOS)", "Push offers", StoryKind.Composite,
    description = "An iOS Safari tab has no web push: only the Share → \"Add to Home Screen\" steps; \"got it\" closes them.",
    states = states.take(2),
    canvas = canvas,
) {
    InstallOfferDialog(manual = true, onChoice = { event(it.name.lowercase()) })
}

private val turnOn = Story(
    "turn_on", "Turn on notifications", "Push offers", StoryKind.Composite,
    description = "The OS already allows notifications but push is off for this account: nothing is turned on before this tap.",
    states = states,
    canvas = canvas,
) {
    TurnOnOfferDialog(onChoice = { event(it.name.lowercase()) })
}

/** The push offers' stories. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "push",
    title = "Push offers",
    stories = listOf(install, installManual, turnOn),
    environment = StoryEnvironment(locales = listOf("en", "ru")),
)
