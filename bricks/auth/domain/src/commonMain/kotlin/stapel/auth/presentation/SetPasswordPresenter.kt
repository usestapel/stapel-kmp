package stapel.auth.presentation

import stapel.auth.StapelAuth
import stapel.auth.api.model.AuthResponse
import stapel.auth.api.model.PasswordChangedResponse
import stapel.auth.api.model.PasswordOtpMethod
import stapel.auth.api.model.PasswordOtpRequest
import stapel.auth.api.model.PasswordOtpVerify
import stapel.auth.error.AuthError
import stapel.auth.error.AuthErrorReason
import stapel.auth.model.OtpChannel
import stapel.auth.session.Completion
import stapel.mvi.Presenter
import stapel.mvi.PresenterContext
import stapel.result.StapelResult

/** A verified contact of the signed-in account a password code can be sent to. */
public data class PasswordCodeTarget(
    /** How the code travels. */
    val channel: OtpChannel,
    /** Where it goes, masked by the server; null when it does not say. */
    val target: String?,
)

/** State of [SetPasswordPresenter]. */
public sealed interface SetPasswordState {
    /** Reading where a code can go. */
    public data object Loading : SetPasswordState

    /** That read failed. */
    public data class LoadFailed(
        /** Why. */
        val error: AuthError,
    ) : SetPasswordState

    /** The account has no verified e-mail or phone to send a code to. */
    public data object NoContact : SetPasswordState

    /** Pick where the code goes. */
    public data class Choose(
        /** The verified contacts. */
        val targets: List<PasswordCodeTarget>,
        /** The channel a code is being requested on. */
        val sending: OtpChannel? = null,
        /** Why the last request was refused. */
        val error: AuthError? = null,
    ) : SetPasswordState

    /** A code was sent: it and the new password go together. */
    public data class CodeSent(
        /** The channel. */
        val channel: OtpChannel,
        /** Where it went, masked. */
        val maskedTarget: String,
        /** Digits of the code. */
        val codeLength: Int,
        /** The new password is being set. */
        val submitting: Boolean = false,
        /** Why the last attempt was refused. */
        val error: AuthError? = null,
    ) : SetPasswordState

    /** The password is set. */
    public data object Done : SetPasswordState
}

/** Intents of [SetPasswordPresenter]. */
public sealed interface SetPasswordIntent {
    /** Starts over: reads the contacts a code can go to. */
    public data object Start : SetPasswordIntent

    /** Requests a code over [channel]. */
    public data class SendCode(
        /** The channel. */
        val channel: OtpChannel,
    ) : SetPasswordIntent

    /** Sets [newPassword], proved by [code]. */
    public data class Submit(
        /** The code. */
        val code: String,
        /** The password. Never kept in state. */
        val newPassword: String,
    ) : SetPasswordIntent {
        /** Redacted. */
        override fun toString(): String = "Submit"
    }

    /** From the code step back to the choice of contact. */
    public data object Back : SetPasswordIntent
}

/**
 * Sets the signed-in account's password, proved by a code to one of its verified contacts
 * (`password/change/otp/…`), so it works for an account that has none. Offer it only where
 * `AuthCapabilities.passwordManagement` is true. Starts on [SetPasswordIntent.Start].
 */
public class SetPasswordPresenter(private val auth: StapelAuth, context: PresenterContext) :
    Presenter<SetPasswordState, SetPasswordIntent, Nothing>(SetPasswordState.Loading, context) {

    private var targets: List<PasswordCodeTarget> = emptyList()

    override suspend fun handle(intent: SetPasswordIntent) {
        when (intent) {
            SetPasswordIntent.Start -> load()
            is SetPasswordIntent.SendCode -> send(intent.channel)
            is SetPasswordIntent.Submit -> submit(intent.code.trim(), intent.newPassword)
            SetPasswordIntent.Back -> if (state.value is SetPasswordState.CodeSent) reduce { SetPasswordState.Choose(targets) }
        }
    }

    private fun load() {
        reduce { SetPasswordState.Loading }
        launch(KEY) {
            when (val r = auth.api.getPasswordMethods()) {
                is StapelResult.Ok -> {
                    targets = r.value.methods.mapNotNull { m ->
                        when (m.method.wire) {
                            "email" -> PasswordCodeTarget(OtpChannel.Email, m.target)
                            "phone" -> PasswordCodeTarget(OtpChannel.Phone, m.target)
                            else -> null
                        }
                    }
                    reduce { if (targets.isEmpty()) SetPasswordState.NoContact else SetPasswordState.Choose(targets) }
                }
                is StapelResult.Err -> reduce { SetPasswordState.LoadFailed(AuthError.of(r.error)) }
            }
        }
    }

    private fun send(channel: OtpChannel) {
        val current = state.value as? SetPasswordState.Choose ?: return
        if (current.sending != null) return
        reduce { current.copy(sending = channel, error = null) }
        launch(KEY) {
            val otp = (auth.capabilities.get() as? StapelResult.Ok)?.value?.otp
            when (val r = auth.api.passwordChangeOtpRequest(PasswordOtpRequest(channel.method()))) {
                is StapelResult.Ok -> reduce {
                    SetPasswordState.CodeSent(channel, r.value.target, otp?.codeLength(channel) ?: FALLBACK_CODE_LENGTH)
                }
                is StapelResult.Err -> reduce { current.copy(sending = null, error = AuthError.of(r.error)) }
            }
        }
    }

    private fun submit(code: String, newPassword: String) {
        val sent = state.value as? SetPasswordState.CodeSent ?: return
        if (sent.submitting) return
        reduce { sent.copy(submitting = true, error = null) }
        launch(KEY) {
            val refused: AuthError? = when (val r = auth.api.passwordChangeOtpVerify(PasswordOtpVerify(sent.channel.method(), code, newPassword))) {
                is StapelResult.Ok -> when (val answer = r.value) {
                    is PasswordChangedResponse -> null
                    // A guest promoted by the proof comes back signed in again.
                    is AuthResponse -> (auth.sessionImpl.sessionOrRefusal(answer) as? Completion.Refused)?.error
                    else -> AuthError(AuthErrorReason.Unsupported, null)
                }
                is StapelResult.Err -> AuthError.of(r.error)
            }
            if (refused == null) {
                auth.notices.passwordSet()
                reduce { SetPasswordState.Done }
            } else {
                reduce { sent.copy(submitting = false, error = refused) }
            }
        }
    }

    private fun OtpChannel.method(): PasswordOtpMethod = if (this == OtpChannel.Phone) PasswordOtpMethod.Phone else PasswordOtpMethod.Email

    private companion object {
        const val KEY = "set-password"
        const val FALLBACK_CODE_LENGTH = 6
    }
}
