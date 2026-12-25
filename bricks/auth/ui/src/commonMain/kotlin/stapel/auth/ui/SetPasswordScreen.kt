package stapel.auth.ui

import androidx.compose.runtime.remember
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import stapel.runtime.Untracked
import stapel.ui.ErrorState
import stapel.ui.HandlerRecords
import stapel.ui.StapelBanner
import stapel.ui.StapelButton
import stapel.ui.StapelCodeField
import stapel.ui.StapelProgress
import stapel.ui.StapelText
import stapel.ui.StapelTheme
import stapel.ui.StapelTone
import stapel.ui.TrackedAction
import stapel.ui.skin.ButtonVariant
import stapel.ui.stapelString
import stapel.ui.tracked

/**
 * Setting a password proved by a code: pick the contact, enter the code and the new password twice, done.
 * Leaving ([SetPasswordEvent.Close]) is offered at every step.
 */
@Composable
public fun SetPasswordScreen(state: SetPasswordScreenState, onEvent: (SetPasswordEvent) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().testTag(AuthTestTags.SET_PASSWORD), verticalArrangement = Arrangement.spacedBy(StapelTheme.spacing.s3)) {
        AuthHeading(stapelString(AuthUiStrings.SetPassword))
        when (state) {
            SetPasswordScreenState.Loading -> StapelProgress(label = stapelString(stapel.i18n.CoreUiStrings.Loading))
            is SetPasswordScreenState.LoadFailed ->
                ErrorState(state.error, retry = TrackedAction({ onEvent(SetPasswordEvent.Retry) }, AuthUiEvents.MethodsRetried))
            SetPasswordScreenState.NoContact -> StapelBanner(StapelTone.Info, stapelString(AuthUiStrings.SetPasswordNoContact))
            is SetPasswordScreenState.Choose -> {
                for (target in state.targets) {
                    StapelButton(
                        stapelString(AuthUiStrings.SetPasswordSendTo, "target" to target.masked),
                        onClick = { onEvent(SetPasswordEvent.SendCode(target.method)) },
                        variant = ButtonVariant.Secondary,
                        enabled = !state.busy,
                        fillWidth = true,
                        testTag = "${AuthTestTags.SET_PASSWORD_SEND}.${target.method.wire()}",
                        event = AuthUiEvents.SetPasswordCodeRequested.with("method" to target.method.wire()),
                    )
                }
                FormError(state.error)
            }
            is SetPasswordScreenState.Code -> CodeAndPassword(state, onEvent)
            SetPasswordScreenState.Done -> StapelBanner(StapelTone.Success, stapelString(AuthUiStrings.SetPasswordDone))
        }
        StapelButton(
            stapelString(if (state == SetPasswordScreenState.Done) AuthUiStrings.PasswordRemovedContinue else AuthUiStrings.GuestNotNow),
            onClick = { onEvent(SetPasswordEvent.Close) },
            variant = if (state == SetPasswordScreenState.Done) ButtonVariant.Primary else ButtonVariant.Text,
            fillWidth = true,
            testTag = AuthTestTags.SET_PASSWORD_CLOSE,
            event = Untracked("leaves the screen; setting the password is recorded by its submit"),
        )
    }
}

@Composable
private fun CodeAndPassword(state: SetPasswordScreenState.Code, onEvent: (SetPasswordEvent) -> Unit) {
    val code = remember { TextFieldState() }
    val password = remember { TextFieldState() }
    val confirm = remember { TextFieldState() }
    var mismatch by rememberSaveable { mutableStateOf(false) }
    val ready = code.text.length == state.codeLength && password.text.isNotEmpty() && confirm.text.isNotEmpty()
    val submit = tracked(AuthUiEvents.SetPasswordSubmitted) {
        mismatch = password.text.toString() != confirm.text.toString()
        if (ready && !mismatch && !state.busy) onEvent(SetPasswordEvent.Submit(code.text.toString(), password.text.toString()))
    }
    StapelText(stapelString(AuthUiStrings.OtpSentTo, "target" to state.maskedTarget), color = StapelTheme.colors.textMuted)
    StapelCodeField(
        code,
        length = state.codeLength,
        label = stapelString(AuthUiStrings.OtpEnterCode),
        enabled = !state.busy,
        testTag = AuthTestTags.SET_PASSWORD_CODE,
    )
    PasswordPair(
        password, confirm,
        newLabel = stapelString(AuthUiStrings.ForcedChangeNewLabel),
        confirmLabel = stapelString(AuthUiStrings.ForcedChangeConfirmLabel),
        mismatchText = if (mismatch) stapelString(AuthUiStrings.ForcedChangeMismatch) else null,
        serverError = null,
        enabled = !state.busy,
        onDone = submit,
    )
    FormError(state.error)
    StapelButton(
        stapelString(AuthUiStrings.SetPasswordSubmit),
        onClick = submit,
        enabled = ready,
        loading = state.busy,
        fillWidth = true,
        testTag = AuthTestTags.SET_PASSWORD_SUBMIT,
        event = HandlerRecords,
    )
    StapelButton(
        stapelString(AuthUiStrings.EditIdentifier),
        onClick = { onEvent(SetPasswordEvent.Back) },
        variant = ButtonVariant.Text,
        enabled = !state.busy,
        fillWidth = true,
        event = Untracked("back to the choice of contact"),
    )
}
