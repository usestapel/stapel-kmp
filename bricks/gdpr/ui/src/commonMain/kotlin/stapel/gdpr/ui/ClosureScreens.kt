package stapel.gdpr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import stapel.gdpr.ClosingFailure
import stapel.gdpr.ClosingState
import stapel.gdpr.ClosureAvailability
import stapel.gdpr.SignInClosure
import stapel.gdpr.presentation.CloseAccountIntent
import stapel.gdpr.presentation.CloseAccountState
import stapel.gdpr.presentation.SignInClosureIntent
import stapel.i18n.StringKey
import stapel.runtime.Untracked
import stapel.ui.ErrorState
import stapel.ui.PaneMeasure
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelDialog
import stapel.ui.StapelPage
import stapel.ui.StapelProgress
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.StapelToggle
import stapel.ui.StapelTone
import stapel.ui.skin.ButtonSpec
import stapel.ui.skin.ButtonVariant
import stapel.ui.skin.DialogActionsLayout
import stapel.ui.skin.ToggleKind
import stapel.ui.stapelString
import kotlin.time.Instant

/** The day of [instant] in the person's time zone, written in their language. */
@Composable
internal fun closingDate(instant: Instant, zone: TimeZone = LocalGdprTimeZone.current): String {
    val day = instant.toLocalDateTime(zone).date
    return stapelString(GdprStrings.Date, "day" to day.day, "month" to stapelString(GdprStrings.Months[day.month.ordinal]), "year" to day.year)
}

@Composable
private fun closesOn(at: Instant?): String =
    if (at == null) stapelString(GdprStrings.ClosesUndated) else stapelString(GdprStrings.ClosesOn, "date" to closingDate(at))

/** The privacy page: what closing the account does, the way to it, and what came of it. */
@Composable
public fun PrivacyScreen(state: CloseAccountState, onIntent: (CloseAccountIntent) -> Unit, modifier: Modifier = Modifier) {
    StapelPage(modifier.testTag(GdprTestTags.PRIVACY), measure = PaneMeasure.Reading) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            StapelScreenTitle(stapelString(GdprStrings.CloseHeading))
            StapelText(stapelString(GdprStrings.CloseExplain), color = StapelTheme.colors.textMuted)
            if (state.availability == ClosureAvailability.CrossOriginPage) {
                StapelBanner(StapelTone.Info, stapelString(GdprStrings.CrossOrigin), testTag = GdprTestTags.STATUS)
                return@Column
            }
            when (val closing = state.closing) {
                ClosingState.Idle -> Unit
                ClosingState.Confirming -> Running(stapelString(GdprStrings.Confirming))
                ClosingState.Closing -> Running(stapelString(GdprStrings.Closing))
                ClosingState.Unconfirmed -> StapelBanner(StapelTone.Warning, stapelString(GdprStrings.Unconfirmed), testTag = GdprTestTags.STATUS)
                is ClosingState.Failed -> Failure(closing, onIntent)
                is ClosingState.Requested -> StapelBanner(
                    StapelTone.Info, closesOn(closing.graceEndsAt), title = stapelString(GdprStrings.Requested), testTag = GdprTestTags.STATUS,
                )
            }
            if (state.closing == ClosingState.Unconfirmed) {
                StapelButton(
                    stapelString(GdprStrings.Recheck), { onIntent(CloseAccountIntent.Recheck) },
                    fillWidth = true, testTag = GdprTestTags.RECHECK, event = GdprUiEvents.Rechecked,
                )
            } else if (!state.busy) {
                StapelButton(
                    stapelString(GdprStrings.CloseInitiate), { onIntent(CloseAccountIntent.Ask) },
                    variant = ButtonVariant.Danger, fillWidth = true, testTag = GdprTestTags.CLOSE, event = GdprUiEvents.CloseAsked,
                )
            }
        }
    }
}

@Composable
private fun Running(what: String) {
    StapelProgress()
    StapelText(what, color = StapelTheme.colors.textMuted)
}

@Composable
private fun Failure(failed: ClosingState.Failed, onIntent: (CloseAccountIntent) -> Unit) {
    val at = failed.graceEndsAt
    StapelBanner(
        if (failed.reason == ClosingFailure.AlreadyRunning || failed.reason == ClosingFailure.LegalHold) StapelTone.Warning else StapelTone.Error,
        stapelString(failed.reason.text()),
        detail = if (at != null) closesOn(at) else null,
        onDismiss = { onIntent(CloseAccountIntent.DismissFailure) },
        testTag = GdprTestTags.STATUS,
    )
}

private fun ClosingFailure.text(): StringKey = when (this) {
    ClosingFailure.AlreadyRunning -> GdprStrings.AlreadyRunning
    ClosingFailure.LegalHold -> GdprStrings.LegalHold
    ClosingFailure.RateLimited -> GdprStrings.RateLimited
    ClosingFailure.Unavailable -> GdprStrings.Unavailable
    ClosingFailure.NotConfirmed -> GdprStrings.NotConfirmed
    ClosingFailure.CannotKeepToken -> GdprStrings.CannotKeep
    ClosingFailure.CrossOriginPage -> GdprStrings.CrossOrigin
    ClosingFailure.Network -> GdprStrings.Network
    ClosingFailure.Other -> GdprStrings.Failed
}

/**
 * The question: what happens, a box to tick, and only then the closing. The box stands where no tap that opened the
 * question can reach it, and nothing has to be typed, which a word in another language or a screen reader makes hard.
 */
@Composable
public fun ConfirmCloseDialog(state: CloseAccountState, onIntent: (CloseAccountIntent) -> Unit) {
    // Never saved: a question restored with the screen is asked anew.
    var understood by remember { mutableStateOf(false) }
    StapelDialog(
        onDismiss = { onIntent(CloseAccountIntent.Decline) },
        title = stapelString(GdprStrings.ConfirmTitle),
        testTag = GdprTestTags.CONFIRM,
        actionsLayout = DialogActionsLayout.Stacked,
        scrollContent = true,
        actions = listOf(
            ButtonSpec(
                stapelString(GdprStrings.ConfirmOk), { onIntent(CloseAccountIntent.Confirm) }, variant = ButtonVariant.Danger,
                gatedReason = if (understood) null else stapelString(GdprStrings.ConfirmUnderstoodFirst),
                testTag = GdprTestTags.CONFIRM_OK, event = GdprUiEvents.CloseConfirmed,
            ),
            ButtonSpec(
                stapelString(GdprStrings.ConfirmCancel), { onIntent(CloseAccountIntent.Decline) }, variant = ButtonVariant.Secondary,
                testTag = GdprTestTags.CONFIRM_CANCEL, event = GdprUiEvents.CloseDeclined,
            ),
        ),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
            StapelText(stapelString(GdprStrings.ConfirmBody))
            if ((state.availability as? ClosureAvailability.Available)?.cancelOnlyWhileOpen == true) {
                StapelBanner(StapelTone.Warning, stapelString(GdprStrings.ConfirmWhileOpen))
            }
            StapelToggle(
                ToggleKind.Checkbox, understood, { understood = it }, stapelString(GdprStrings.ConfirmUnderstood),
                testTag = GdprTestTags.CONFIRM_UNDERSTOOD, event = Untracked("a step of the question; the answer is recorded"),
            )
        }
    }
}

/** What the sign-in screen says of a closure: when the account closes with the way to cancel it, or how that ended. */
@Composable
public fun SignInClosurePanel(state: SignInClosure, onIntent: (SignInClosureIntent) -> Unit, modifier: Modifier = Modifier) {
    val dismiss = { onIntent(SignInClosureIntent.Dismiss) }
    when (state) {
        SignInClosure.None -> Unit
        SignInClosure.Cancelled ->
            StapelBanner(StapelTone.Success, stapelString(GdprStrings.Cancelled), modifier, onDismiss = dismiss, testTag = GdprTestTags.ON_SIGN_IN)
        SignInClosure.TooLate ->
            StapelBanner(StapelTone.Warning, stapelString(GdprStrings.TooLate), modifier, onDismiss = dismiss, testTag = GdprTestTags.ON_SIGN_IN)
        SignInClosure.NothingToCancel ->
            StapelBanner(StapelTone.Info, stapelString(GdprStrings.NothingToCancel), modifier, onDismiss = dismiss, testTag = GdprTestTags.ON_SIGN_IN)
        is SignInClosure.Pending -> Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s2)) {
            StapelBanner(
                StapelTone.Warning, closesOn(state.graceEndsAt), title = stapelString(GdprStrings.Requested),
                detail = if (state.canCancel) null else stapelString(GdprStrings.NotFromHere),
                // On a device that changed hands it is somebody else's; their next refused sign-in brings it back.
                onDismiss = dismiss.takeUnless { state.cancelling },
                testTag = GdprTestTags.ON_SIGN_IN,
            )
            val error = state.error
            if (error != null) {
                ErrorState(error, testTag = GdprTestTags.CANCEL_ERROR)
            } else if (state.failed) {
                StapelBanner(StapelTone.Error, stapelString(GdprStrings.CancelFailed), testTag = GdprTestTags.CANCEL_ERROR)
            }
            if (state.canCancel) {
                StapelButton(
                    stapelString(GdprStrings.Cancel), { onIntent(SignInClosureIntent.Cancel) }, variant = ButtonVariant.Secondary,
                    loading = state.cancelling, fillWidth = true, testTag = GdprTestTags.CANCEL, event = GdprUiEvents.CancelRequested,
                )
            }
        }
    }
}
