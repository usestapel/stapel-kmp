package stapel.auth.presentation

import kotlinx.coroutines.withContext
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
import stapel.session.SessionState
import stapel.wire.CallAccount
import stapel.wire.sameAccount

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
    public data class Done(
        /** The account it was set for; null when the session named none. */
        val accountId: String?,
    ) : SetPasswordState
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
 * `AuthCapabilities.passwordManagement` is true; anywhere else [SetPasswordIntent.Start] fails with
 * `AuthErrorReason.Unsupported` and nothing is sent.
 *
 * What [SetPasswordIntent.Start] found signed in is who the password is for: every call is made as that account or not
 * at all, and once its session is over the state returns to [SetPasswordState.Loading] and the answer is dropped.
 */
public class SetPasswordPresenter(private val auth: StapelAuth, context: PresenterContext) :
    Presenter<SetPasswordState, SetPasswordIntent, Nothing>(SetPasswordState.Loading, context) {

    private var targets: List<PasswordCodeTarget> = emptyList()

    /** The session [SetPasswordIntent.Start] was asked in. */
    private class Asker(val generation: Long, val accountId: String?)

    private var asker: Asker? = null

    override suspend fun handle(intent: SetPasswordIntent) {
        when (intent) {
            SetPasswordIntent.Start -> load()
            is SetPasswordIntent.SendCode -> send(intent.channel)
            is SetPasswordIntent.Submit -> submit(intent.code.trim(), intent.newPassword)
            SetPasswordIntent.Back -> if (state.value is SetPasswordState.CodeSent) {
                if (asker?.let(::stands) == true) reduce { SetPasswordState.Choose(targets) } else drop()
            }
        }
    }

    private fun load() {
        asker = null
        targets = emptyList()
        reduce { SetPasswordState.Loading }
        launch(KEY) {
            val session = auth.sessionManager.awaitReady()
            val generation = session.generation()
            if (generation == null) return@launch fail(AuthError(AuthErrorReason.Unauthenticated, null))
            val who = Asker(generation, session.accountId())
            when (val capabilities = auth.capabilities.get()) {
                is StapelResult.Err -> return@launch fail(capabilities.error)
                is StapelResult.Ok -> if (!capabilities.value.passwordManagement) return@launch fail(AuthError(AuthErrorReason.Unsupported, null))
            }
            asker = who
            val r = asAsker(who) { auth.api.getPasswordMethods() } ?: return@launch drop()
            if (!stands(who)) return@launch drop()
            when (r) {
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
                is StapelResult.Err -> fail(AuthError.of(r.error))
            }
        }
    }

    private fun send(channel: OtpChannel) {
        val current = state.value as? SetPasswordState.Choose ?: return
        if (current.sending != null) return
        val who = asker ?: return drop()
        reduce { current.copy(sending = channel, error = null) }
        launch(KEY) {
            val otp = (auth.capabilities.get() as? StapelResult.Ok)?.value?.otp
            val r = asAsker(who) { auth.api.passwordChangeOtpRequest(PasswordOtpRequest(channel.method())) } ?: return@launch drop()
            if (!stands(who)) return@launch drop()
            when (r) {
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
        val who = asker ?: return drop()
        reduce { sent.copy(submitting = true, error = null) }
        launch(KEY) {
            // The answer may sign a promoted guest in again.
            val proved = auth.sessionManager.signingIn { prove(who, PasswordOtpVerify(sent.channel.method(), code, newPassword)) }
            val refused = (proved ?: return@launch drop()).refused
            if (refused == null) {
                val account = who.accountId ?: auth.sessionManager.state.value.accountId()
                reduce { SetPasswordState.Done(account) }
            } else {
                reduce { sent.copy(submitting = false, error = refused) }
            }
        }
    }

    private class Proved(val refused: AuthError?)

    /** Null when the session of [who] is over. */
    private suspend fun prove(who: Asker, proof: PasswordOtpVerify): Proved? {
        val r = asAsker(who) { auth.api.passwordChangeOtpVerify(proof) } ?: return null
        val answer = (r as? StapelResult.Ok)?.value
        // Set on the server, whoever is signed in by now.
        if (answer is PasswordChangedResponse || answer is AuthResponse) auth.notices.passwordSet(who.accountId)
        if (!stands(who)) return null
        return when (r) {
            is StapelResult.Ok -> when (answer) {
                is PasswordChangedResponse -> Proved(null)
                // A guest promoted by the proof comes back signed in again.
                is AuthResponse -> Proved((auth.sessionImpl.sessionOrRefusal(answer) as? Completion.Refused)?.error)
                else -> Proved(AuthError(AuthErrorReason.Unsupported, null))
            }
            is StapelResult.Err -> Proved(AuthError.of(r.error))
        }
    }

    /** [call] made as [who] or not at all; null when that session is already over. */
    private suspend fun <T> asAsker(who: Asker, call: suspend () -> T): T? {
        if (!stands(who)) return null
        // A cookie session may learn whose it is after it was asked about.
        val account = who.accountId ?: auth.sessionManager.state.value.accountId()
        return withContext(CallAccount(account)) { call() }
    }

    private fun stands(who: Asker): Boolean {
        val session = auth.sessionManager.state.value
        if (session.generation() != who.generation) return false
        val now = session.accountId()
        return who.accountId == null || now == null || sameAccount(who.accountId, now)
    }

    private fun drop() {
        asker = null
        targets = emptyList()
        reduce { SetPasswordState.Loading }
    }

    private fun fail(error: AuthError) {
        reduce { SetPasswordState.LoadFailed(error) }
    }

    private fun SessionState.generation(): Long? = when (this) {
        is SessionState.Authenticated -> generation
        is SessionState.Anonymous -> generation
        else -> null
    }

    private fun SessionState.accountId(): String? = when (this) {
        is SessionState.Authenticated -> accountId
        is SessionState.Anonymous -> accountId
        else -> null
    }

    private fun OtpChannel.method(): PasswordOtpMethod = if (this == OtpChannel.Phone) PasswordOtpMethod.Phone else PasswordOtpMethod.Email

    private companion object {
        const val KEY = "set-password"
        const val FALLBACK_CODE_LENGTH = 6
    }
}
