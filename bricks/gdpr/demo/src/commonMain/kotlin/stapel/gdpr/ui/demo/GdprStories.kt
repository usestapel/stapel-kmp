package stapel.gdpr.ui.demo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import stapel.gdpr.ClosingFailure
import stapel.gdpr.ClosingState
import stapel.gdpr.ClosureAvailability
import stapel.gdpr.SignInClosure
import stapel.gdpr.error.GdprError
import stapel.gdpr.presentation.CloseAccountState
import stapel.gdpr.ui.ConfirmCloseDialog
import stapel.gdpr.ui.GdprUiBundle
import stapel.gdpr.ui.PrivacyScreen
import stapel.gdpr.ui.SignInClosurePanel
import stapel.gdpr.ui.gdprErrorCatalogs
import stapel.result.TransportFailure
import stapel.result.text.ErrorTextResolver
import stapel.showcase.CanvasOptions
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import stapel.ui.LocalStapelErrorText
import kotlin.time.Instant

private val ru = listOf(StoryState.Default, StoryState("ru", "Russian", locale = "ru"))
private val end = Instant.parse("2027-03-08T12:00:00Z")
private val open = CloseAccountState(ClosureAvailability.Available())

private fun story(id: String, title: String, screen: String, content: @Composable StoryScope.() -> Unit): Story =
    Story(id, title, "Privacy", StoryKind.Screen, states = ru, covers = setOf(StoryTarget.Screen(screen)), content = content)

/** A story of a layer over the page: its height is the canvas's, a layer has none to measure. */
private fun layer(id: String, title: String, state: CloseAccountState): Story = Story(
    id, title, "Privacy", StoryKind.Component,
    states = ru, covers = setOf(StoryTarget.Screen("Confirm")), canvas = CanvasOptions(padding = 0.dp, height = 640.dp),
) { ConfirmCloseDialog(state) { event(it.toString()) } }

private fun privacy(id: String, title: String, state: CloseAccountState): Story =
    story("privacy.$id", title, "Privacy") { PrivacyScreen(state, { event(it.toString()) }) }

private fun signIn(id: String, title: String, state: SignInClosure): Story =
    story("sign_in.$id", title, "OnSignIn") { SignInClosurePanel(state, { event(it.toString()) }) }

private val failures = listOf(
    Triple("already_running", "A closure already runs", ClosingState.Failed(ClosingFailure.AlreadyRunning, graceEndsAt = end)),
    Triple("legal_hold", "A legal hold", ClosingState.Failed(ClosingFailure.LegalHold)),
    Triple("rate_limited", "Too many attempts", ClosingState.Failed(ClosingFailure.RateLimited)),
    Triple("unavailable", "The server cannot now", ClosingState.Failed(ClosingFailure.Unavailable)),
    Triple("not_confirmed", "The app could not confirm the person", ClosingState.Failed(ClosingFailure.NotConfirmed)),
    Triple("cannot_keep", "The device cannot keep the token", ClosingState.Failed(ClosingFailure.CannotKeepToken)),
    Triple("network", "No connection", ClosingState.Failed(ClosingFailure.Network)),
    Triple("other", "Refused", ClosingState.Failed(ClosingFailure.Other)),
)

private val stories: List<Story> = listOf(
    privacy("idle", "The page", open),
    layer("confirm", "The question", open),
    layer("confirm.browser", "The question in a browser", open.copy(availability = ClosureAvailability.Available(cancelOnlyWhileOpen = true))),
    privacy("confirming", "The app confirms the person", open.copy(closing = ClosingState.Confirming)),
    privacy("closing", "The closure is requested", open.copy(closing = ClosingState.Closing)),
    privacy("requested", "Requested", open.copy(closing = ClosingState.Requested(end))),
    privacy("requested.undated", "Requested, the date unknown", open.copy(closing = ClosingState.Requested(null))),
    privacy("unconfirmed", "No answer came", open.copy(closing = ClosingState.Unconfirmed)),
    privacy("cross_origin", "A page on another origin", CloseAccountState(ClosureAvailability.CrossOriginPage)),
) + failures.map { (id, title, state) -> privacy("failed.$id", title, open.copy(closing = state)) } + listOf(
    signIn("pending", "Can be cancelled", SignInClosure.Pending(end, canCancel = true)),
    signIn("cancelling", "Being cancelled", SignInClosure.Pending(end, canCancel = true, cancelling = true)),
    signIn("failed", "Not cancelled", SignInClosure.Pending(end, canCancel = true, failed = true)),
    signIn("offline", "Not cancelled, offline", SignInClosure.Pending(end, canCancel = true, error = GdprError.of(TransportFailure.Offline("demo")), failed = true)),
    signIn("elsewhere", "Cannot be cancelled here", SignInClosure.Pending(end, canCancel = false)),
    signIn("undated", "The date and the token are lost", SignInClosure.Pending(null, canCancel = false)),
    signIn("cancelled", "Cancelled", SignInClosure.Cancelled),
    signIn("too_late", "Too late", SignInClosure.TooLate),
    signIn("nothing", "Nothing to cancel", SignInClosure.NothingToCancel),
)

/** The stories of the closure screens. */
val storyCatalog: StoryCatalog = StoryCatalog(
    id = "gdpr",
    title = "Privacy",
    stories = stories,
    environment = StoryEnvironment(
        bundles = listOf(GdprUiBundle),
        locales = listOf("en", "ru"),
        provide = { content ->
            CompositionLocalProvider(LocalStapelErrorText provides ErrorTextResolver(gdprErrorCatalogs())) { content() }
        },
    ),
)
