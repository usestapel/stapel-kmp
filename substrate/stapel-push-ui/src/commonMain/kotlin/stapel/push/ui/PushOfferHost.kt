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
import stapel.push.OfferChoice
import stapel.push.PushOffer
import stapel.push.PushOffers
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

/** Test tags of the install sheet. */
public object PushOfferTags {
    /** The dialog pane. */
    public const val INSTALL: String = "stapel.push.offer.install"

    /** Install / got it. */
    public const val PRIMARY: String = "stapel.push.offer.primary"

    /** Not now. */
    public const val LATER: String = "stapel.push.offer.later"

    /** Don't ask again. */
    public const val NEVER: String = "stapel.push.offer.never"
}

/**
 * The install-then-push flow: place it once near the app root, inside the theme and next to
 * `StapelPermissionsHost` (whose sheet is the push explanation), and call [PushOffers.meaningfulAction] after
 * the person's first meaningful act. It draws the install sheet when [offers] has one due (a bottom sheet on a
 * phone, a modal otherwise) and runs the push step through `PushController.enable()`.
 */
@Composable
public fun StapelPushOfferHost(offers: PushOffers) {
    val due by offers.due.collectAsState()
    val scope = rememberCoroutineScope()
    when (val offer = due) {
        PushOffer.Push -> LaunchedEffect(offer) { offers.answer(offer, OfferChoice.Accept) }
        PushOffer.Install, PushOffer.InstallManual ->
            InstallOfferDialog(manual = offer == PushOffer.InstallManual) { choice -> scope.launch { offers.answer(offer, choice) } }
        null -> Unit
    }
}

/**
 * The install sheet, stateless: [manual] shows iOS Safari's Share → "Add to Home Screen" steps (its main
 * button only closes it), otherwise the main button opens the browser's install dialog. [onChoice] gets
 * [OfferChoice.Accept], [OfferChoice.Later] (also back and an outside tap) or [OfferChoice.Never].
 */
@Composable
public fun InstallOfferDialog(manual: Boolean, onChoice: (OfferChoice) -> Unit) {
    val text = offerTexts()
    val sheet = StapelTheme.layout.dialogSurface == DialogSurface.Sheet
    StapelDialog(
        onDismiss = { onChoice(OfferChoice.Later) },
        title = text.title,
        testTag = PushOfferTags.INSTALL,
        icon = DialogIcon(StapelIcon("download")),
        headerAlignment = DialogHeaderAlignment.Center,
        actions = listOfNotNull(
            ButtonSpec(
                if (manual) text.gotIt else text.install, { onChoice(if (manual) OfferChoice.Later else OfferChoice.Accept) },
                testTag = PushOfferTags.PRIMARY, event = answered(manual, if (manual) "later" else "accept"),
            ),
            if (manual) {
                null
            } else {
                ButtonSpec(text.later, { onChoice(OfferChoice.Later) }, variant = ButtonVariant.Secondary, testTag = PushOfferTags.LATER, event = answered(manual, "later"))
            },
            ButtonSpec(text.never, { onChoice(OfferChoice.Never) }, variant = ButtonVariant.Text, testTag = PushOfferTags.NEVER, event = answered(manual, "never")),
        ),
        actionsLayout = if (sheet) DialogActionsLayout.Stacked else DialogActionsLayout.End,
    ) {
        StapelText(
            if (manual) text.manualBody else text.body,
            color = StapelTheme.colors.textMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun answered(manual: Boolean, choice: String) =
    PushUiEvents.OfferAnswered.with("offer" to if (manual) "install_manual" else "install", "choice" to choice)

private class OfferTexts(val text: (String) -> String) {
    val title get() = text("title")
    val body get() = text("body")
    val manualBody get() = text("manual_body")
    val install get() = text("install")
    val gotIt get() = text("got_it")
    val later get() = text("later")
    val never get() = text("never")
}

/** Copy keys an app may override (`stapel.push.offer.install.<part>`), then this module's en/ru copy. */
@Composable
private fun offerTexts(): OfferTexts {
    val strings = LocalStapelStrings.current
    val locale by strings.locale.collectAsState()
    val own = if (locale.substringBefore('-').substringBefore('_').lowercase() == "ru") OFFER_RU else OFFER_EN
    return OfferTexts { part ->
        val key = "$OFFER_PREFIX$part"
        strings.lookup(key) ?: own[key] ?: key
    }
}
