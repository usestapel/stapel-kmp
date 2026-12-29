package stapel.push.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.launch
import stapel.ui.DialogSurface
import stapel.ui.LocalStapelStrings
import stapel.ui.StapelDialog
import stapel.ui.StapelIcon
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.DialogActionsLayout
import stapel.ui.skin.DialogHeaderAlignment
import stapel.ui.skin.DialogIcon

/** Test tags of the offer sheets. */
public object PushOfferTags {
    /** The install sheet's pane. */
    public const val INSTALL: String = "stapel.push.offer.install"

    /** The turn-on sheet's pane. */
    public const val TURN_ON: String = "stapel.push.offer.turn_on"

    /** Install / got it / turn on. */
    public const val PRIMARY: String = "stapel.push.offer.primary"

    /** Not now. */
    public const val LATER: String = "stapel.push.offer.later"

    /** Don't ask again. */
    public const val NEVER: String = "stapel.push.offer.never"
}

/**
 * The install-then-push flow: place it once near the app root, inside the theme and next to
 * `StapelPermissionsHost` (whose sheet is the push rationale), and call [PushOffers.meaningfulAction] after
 * the person's first meaningful act. It draws what [offers] has due (a bottom sheet on a phone, a modal
 * otherwise): the install sheet, the turn-on sheet, or for [PushOffer.Push] it starts
 * `PushController.enable()`, whose first step is the rationale sheet (no prompt and no registration without
 * its tap). A sheet closes on its answer; the step it started runs in [offers]' own scope, so neither the sheet's
 * nor this host's leaving cancels it or asks a second time; the end of the account's session does.
 */
@Composable
public fun StapelPushOfferHost(offers: PushOffers) {
    val due by offers.due.collectAsState()
    val made by offers.made.collectAsState()
    val scope = rememberCoroutineScope()
    when (val offer = due) {
        PushOffer.Push -> LaunchedEffect(made) { scope.launch { offers.answer(offer, OfferChoice.Accept) } }
        PushOffer.TurnOn -> TurnOnOfferDialog { choice -> scope.launch { offers.answer(offer, choice) } }
        PushOffer.Install, PushOffer.InstallManual ->
            InstallOfferDialog(manual = offer == PushOffer.InstallManual) { choice -> scope.launch { offers.answer(offer, choice) } }
        null -> Unit
    }
}

/**
 * The install sheet, stateless: [manual] shows iOS Safari's Share → "Add to Home Screen" steps (its main
 * button, "got it", only closes it and keeps it quiet like "not now"), otherwise the main button opens the
 * browser's install dialog. [onChoice] gets [OfferChoice.Accept], [OfferChoice.Later] (also back and an
 * outside tap) or [OfferChoice.Never].
 */
@Composable
public fun InstallOfferDialog(manual: Boolean, onChoice: (OfferChoice) -> Unit) {
    val text = offerTexts(OFFER_PREFIX)
    val offer = if (manual) "install_manual" else "install"
    OfferDialog(
        testTag = PushOfferTags.INSTALL,
        icon = StapelIcon("device"),
        title = text("title"),
        body = text(if (manual) "manual_body" else "body"),
        primary = if (manual) {
            ButtonSpec(text("got_it"), { onChoice(OfferChoice.Later) }, testTag = PushOfferTags.PRIMARY, event = answered(offer, "got_it"))
        } else {
            ButtonSpec(text("install"), { onChoice(OfferChoice.Accept) }, testTag = PushOfferTags.PRIMARY, event = answered(offer, "accept"))
        },
        later = if (manual) null else text("later"),
        never = text("never"),
        offer = offer,
        onChoice = onChoice,
    )
}

/**
 * The turn-on sheet, stateless, for an account whose push is off while the OS already allows notifications:
 * "turn on" ([OfferChoice.Accept], then `PushController.enable()`), "not now" ([OfferChoice.Later], also
 * back and an outside tap) or "don't ask again" ([OfferChoice.Never]).
 */
@Composable
public fun TurnOnOfferDialog(onChoice: (OfferChoice) -> Unit) {
    val text = offerTexts(TURN_ON_PREFIX)
    OfferDialog(
        testTag = PushOfferTags.TURN_ON,
        icon = StapelIcon("bell"),
        title = text("title"),
        body = text("body"),
        primary = ButtonSpec(text("turn_on"), { onChoice(OfferChoice.Accept) }, testTag = PushOfferTags.PRIMARY, event = answered("push", "accept")),
        later = text("later"),
        never = text("never"),
        offer = "push",
        onChoice = onChoice,
    )
}

@Composable
private fun OfferDialog(
    testTag: String,
    icon: StapelIcon,
    title: String,
    body: String,
    primary: ButtonSpec,
    later: String?,
    never: String,
    offer: String,
    onChoice: (OfferChoice) -> Unit,
) {
    val sheet = StapelTheme.layout.dialogSurface == DialogSurface.Sheet
    StapelDialog(
        onDismiss = { onChoice(OfferChoice.Later) },
        title = title,
        testTag = testTag,
        scrollContent = true,
        icon = DialogIcon(icon),
        headerAlignment = DialogHeaderAlignment.Center,
        actions = listOfNotNull(
            primary,
            later?.let {
                ButtonSpec(it, { onChoice(OfferChoice.Later) }, variant = ButtonVariant.Secondary, testTag = PushOfferTags.LATER, event = answered(offer, "later"))
            },
            ButtonSpec(never, { onChoice(OfferChoice.Never) }, variant = ButtonVariant.Text, testTag = PushOfferTags.NEVER, event = answered(offer, "never")),
        ),
        actionsLayout = if (sheet) DialogActionsLayout.Stacked else DialogActionsLayout.End,
    ) {
        StapelText(
            body,
            color = StapelTheme.colors.textMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun answered(offer: String, choice: String) = PushUiEvents.OfferAnswered.with("offer" to offer, "choice" to choice)

/** Copy keys an app may override (`<prefix><part>`), then this module's en/ru copy. */
@Composable
private fun offerTexts(prefix: String): (String) -> String {
    val strings = LocalStapelStrings.current
    val locale by strings.locale.collectAsState()
    val own = if (locale.substringBefore('-').substringBefore('_').lowercase() == "ru") OFFER_RU else OFFER_EN
    return { part ->
        val key = "$prefix$part"
        strings.lookup(key) ?: own[key] ?: key
    }
}
