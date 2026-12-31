package stapel.auth.presentation

import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import stapel.auth.StapelAuth
import stapel.auth.api.error.AuthApiError
import stapel.auth.api.model.EmailAuthRequest
import stapel.auth.api.model.EmailAuthVerify
import stapel.auth.api.model.PhoneAuthRequest
import stapel.auth.api.model.PhoneAuthVerify
import stapel.auth.error.AuthError
import stapel.auth.error.AuthErrorReason
import stapel.auth.model.AuthUser
import stapel.auth.model.OtpChannel
import stapel.auth.model.OtpParameters
import stapel.auth.model.SignInOutcome
import stapel.auth.session.accountId
import stapel.auth.session.generation
import stapel.mvi.PresenterContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.session.SessionState
import stapel.wire.CallAccount
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** State of a one-time-code sign-in (`auth.passwordless_login`), e-mail or phone. */
public sealed interface OtpSignInState {
    /** Nothing requested yet. [identifier] keeps what the user typed when they went back to edit it. */
    public data class Idle(
        /** Channel last used. */
        val channel: OtpChannel = OtpChannel.Email,
        /** Identifier last typed. */
        val identifier: String = "",
    ) : OtpSignInState

    /** The code is being requested. */
    public data class Requesting(
        /** Channel. */
        val channel: OtpChannel,
        /** E-mail or phone. */
        val identifier: String,
    ) : OtpSignInState

    /** The code was sent; waiting for it. */
    public data class CodeSent(
        /** Channel. */
        val channel: OtpChannel,
        /** E-mail or phone as typed. */
        val identifier: String,
        /** Where the code went, masked by the server. */
        val maskedTarget: String,
        /** Digits expected (from capabilities). */
        val codeLength: Int,
        /** When the code stops being valid. */
        val expiresAt: Instant,
        /** Time until [OtpSignInIntent.Resend] is accepted; zero when it is. */
        val resendIn: Duration,
        /** True in prototype posture: the code is the server's fixed mock code. */
        val isMock: Boolean,
        /** True while a code is being checked. */
        val verifying: Boolean = false,
        /** The last wrong-code / expired-code error ([AuthError.attemptsRemaining] when sent). */
        val error: AuthError? = null,
    ) : OtpSignInState {
        /** Whether a resend is accepted now. */
        val canResend: Boolean get() = resendIn <= Duration.ZERO
    }

    /** The request was refused (input, captcha, network); a rate limit is [Locked]. */
    public data class RequestFailed(
        /** Channel. */
        val channel: OtpChannel,
        /** Identifier. */
        val identifier: String,
        /** Why. */
        val error: AuthError,
    ) : OtpSignInState

    /**
     * Too many attempts: blocked, locked or rate-limited ([AuthErrorReason.Blocked],
     * [AuthErrorReason.AccountLocked], [AuthErrorReason.RateLimited]) until [until] (null when the
     * server did not say); [error] carries [AuthError.retryAfter] and [AuthError.retryAfterDisplay].
     */
    public data class Locked(
        /** Channel. */
        val channel: OtpChannel,
        /** Identifier. */
        val identifier: String,
        /** End of the lock. */
        val until: Instant?,
        /** The refusal. */
        val error: AuthError,
        /** Time until [OtpSignInIntent.Resend] is accepted, counted down; zero when it is; null when the end is unknown. */
        val retryIn: Duration? = null,
    ) : OtpSignInState

    /** A second factor or first-login step is required. */
    public data class Challenge(
        /** The step. */
        val step: ChallengeStep,
    ) : OtpSignInState

    /**
     * The server refused the form because an account is already signed in (`error.409.already_signed_in`): no
     * code was sent or used and nothing was added to that account. The person continues into the app
     * ([OtpSignInIntent.ContinueSignedIn]) or signs out ([OtpSignInIntent.SignOut]) and tries again.
     */
    public data class AlreadySignedIn(
        /** Channel. */
        val channel: OtpChannel,
        /** E-mail or phone as typed. */
        val identifier: String,
        /** Who is signed in, as far as the session knows; null when it cannot say. */
        val user: AuthUser?,
        /** True while the chosen action runs. */
        val busy: Boolean = false,
    ) : OtpSignInState

    /** Signed in. */
    public data class Done(
        /** The session. */
        val outcome: SignInOutcome.Session,
    ) : OtpSignInState
}

/** Intents of [OtpSignInPresenter]. */
public sealed interface OtpSignInIntent {
    /** Requests a code for [identifier] over [channel]. */
    public data class RequestCode(
        /** Channel. */
        val channel: OtpChannel,
        /** E-mail address or phone number. */
        val identifier: String,
        /**
         * The code proves a contact for the account that is signed in (adding one, or confirming an unconfirmed
         * one) instead of signing in: the request, its resend and the check carry `for_current_account: true`.
         * Without a signed-in account (a guest is not one) the server refuses it
         * ([AuthErrorReason.Unauthenticated]). A sign-in form leaves it false, and nothing is sent. A server
         * whose capabilities say `currentAccountProof = false` ignores the flag.
         */
        val proveForCurrentAccount: Boolean = false,
    ) : OtpSignInIntent

    /** Requests another code; ignored while the resend timer runs, or until a lock is over ([OtpSignInState.Locked.retryIn] is zero). */
    public data object Resend : OtpSignInIntent

    /** Submits [code]. */
    public data class SubmitCode(
        /** The digits. */
        val code: String,
    ) : OtpSignInIntent

    /** From [OtpSignInState.AlreadySignedIn]: adopt the held session ([OtpSignInState.Done]). */
    public data object ContinueSignedIn : OtpSignInIntent

    /**
     * From [OtpSignInState.AlreadySignedIn]: end the held session and return to the form. The app is asked first
     * ([stapel.auth.AuthConfig.confirmSignOut]); when it says no, the state stays.
     */
    public data object SignOut : OtpSignInIntent

    /**
     * Back to [OtpSignInState.Idle] keeping the typed identifier: from the code step, a refusal, a
     * lock, or a challenge (which is abandoned; the server lets its token expire).
     */
    public data object EditIdentifier : OtpSignInIntent
}

/**
 * Sign-in (or sign-up) by a one-time code sent by e-mail or SMS. Run while a guest session is
 * active, it is the guest's upgrade: the server promotes the guest in place or merges it into the
 * existing account, and the session publishes `SessionChange.Promoted` / `Merged` (when `Merged` is
 * sent, and when it is not, is said there).
 *
 * Transitions: `Idle → Requesting → CodeSent | RequestFailed | Locked`;
 * `CodeSent(verifying) → Done | Challenge | CodeSent(error) | Locked`;
 * `Requesting | CodeSent(verifying) → Done` also when the server refuses because the browser already holds a
 * member's session: that session is adopted instead of showing the refusal.
 * `Requesting | CodeSent(verifying) → AlreadySignedIn` on `error.409.already_signed_in`, then
 * `AlreadySignedIn → Done` ([OtpSignInIntent.ContinueSignedIn]) or `→ Idle` ([OtpSignInIntent.SignOut]).
 * With [OtpSignInIntent.RequestCode.proveForCurrentAccount] the same flow proves a contact for the signed-in
 * account; its refusals are shown as they are.
 * [OtpSignInIntent.Resend]: `CodeSent → Requesting`, and `Locked → Requesting` once the lock is over.
 * [OtpSignInIntent.EditIdentifier]: `CodeSent | RequestFailed | Locked | Challenge → Idle`.
 */
public class OtpSignInPresenter(auth: StapelAuth, context: PresenterContext) :
    SignInPresenter<OtpSignInState, OtpSignInIntent>(OtpSignInState.Idle(), context, auth) {

    override suspend fun handle(intent: OtpSignInIntent) {
        when (intent) {
            is OtpSignInIntent.RequestCode -> {
                prover = if (intent.proveForCurrentAccount) auth.sessionManager.awaitReady() else null
                request(intent.channel, intent.identifier.trim())
            }
            OtpSignInIntent.Resend -> when (val s = state.value) {
                is OtpSignInState.CodeSent -> if (s.canResend && !s.verifying) request(s.channel, s.identifier)
                is OtpSignInState.Locked -> if (s.retryIn == Duration.ZERO) request(s.channel, s.identifier)
                else -> Unit
            }
            is OtpSignInIntent.SubmitCode -> submit(intent.code.trim())
            OtpSignInIntent.EditIdentifier -> {
                val (channel, identifier) = when (val s = state.value) {
                    is OtpSignInState.CodeSent -> s.channel to s.identifier
                    is OtpSignInState.RequestFailed -> s.channel to s.identifier
                    is OtpSignInState.Locked -> s.channel to s.identifier
                    is OtpSignInState.Requesting -> s.channel to s.identifier
                    is OtpSignInState.AlreadySignedIn -> s.channel to s.identifier
                    is OtpSignInState.Challenge -> lastRequest ?: (OtpChannel.Email to "")
                    else -> return
                }
                // A keyed launch cancels the previous one: in-flight work, a challenge step and the timer stop here.
                launch(KEY_WORK) {}
                launch(KEY_CHALLENGE) {}
                launch(KEY_TIMER) {}
                reduce { OtpSignInState.Idle(channel, identifier) }
            }
            OtpSignInIntent.ContinueSignedIn -> whenSignedIn { held ->
                val found = auth.sessionImpl.heldMember()
                if (found != null) finish(found) else reduce { OtpSignInState.Idle(held.channel, held.identifier) }
            }
            OtpSignInIntent.SignOut -> whenSignedIn { held ->
                val done = auth.signOut() != null
                reduce { if (done) OtpSignInState.Idle(held.channel, held.identifier) else held }
            }
            is ChallengeIntent -> handleChallenge(intent)
        }
    }

    /** The channel and identifier of the last code request, for the way back from a challenge. */
    private var lastRequest: Pair<OtpChannel, String>? = null

    /** Whose contact the code in flight proves, as signed in when it was asked for; null: it signs in. */
    private var prover: SessionState? = null
    private val forCurrentAccount: Boolean get() = prover != null

    /** [call] of a proof is made as the account that asked for it or not at all; a sign-in is nobody's. */
    private suspend fun <T> asProver(call: suspend () -> T): T {
        val asked = prover ?: return call()
        // A cookie session may learn whose it is after the proof began.
        val account = asked.accountId() ?: auth.sessionManager.state.value.takeIf { it.generation() == asked.generation() }?.accountId()
        return withContext(CallAccount(account)) { call() }
    }

    private fun whenSignedIn(action: suspend (OtpSignInState.AlreadySignedIn) -> Unit) {
        val held = (state.value as? OtpSignInState.AlreadySignedIn)?.takeIf { !it.busy } ?: return
        reduce { held.copy(busy = true) }
        launch(KEY_WORK) { action(held) }
    }

    /**
     * Whether [error] means the browser or the app already holds a session, and the flow left by that door: the
     * server said so ([OtpSignInState.AlreadySignedIn]), or an older one refused the form and the session it is
     * about turns out to exist ([OtpSignInState.Done]).
     */
    private suspend fun leftSignedIn(error: StapelError, channel: OtpChannel, identifier: String): Boolean {
        // A proof for the current account is made over its session: every refusal is about the contact.
        if (forCurrentAccount) return false
        if (error is AuthApiError.AlreadySignedIn) {
            val user = auth.sessionImpl.signedInUser()
            reduce { OtpSignInState.AlreadySignedIn(channel, identifier, user) }
            return true
        }
        finish(auth.sessionImpl.existingSession(error) ?: return false)
        return true
    }

    private fun request(channel: OtpChannel, identifier: String) {
        lastRequest = channel to identifier
        reduce { OtpSignInState.Requesting(channel, identifier) }
        launch(KEY_WORK) {
            val otp = auth.capabilities.get().let { (it as? StapelResult.Ok)?.value }
            val deviceId = auth.deviceIdSource()
            // Null, not false: an omitted field leaves the server to ask an expired access token to be refreshed.
            val proof = true.takeIf { forCurrentAccount }
            val answer = asProver {
                when (channel) {
                    OtpChannel.Email -> auth.api.emailRequest(EmailAuthRequest(email = identifier, deviceId = deviceId, forCurrentAccount = proof))
                    OtpChannel.Phone -> auth.api.phoneRequest(PhoneAuthRequest(phone = identifier, deviceId = deviceId, forCurrentAccount = proof))
                }
            }
            when (answer) {
                is StapelResult.Ok -> {
                    val params = otp?.otp ?: FALLBACK_OTP
                    val now = auth.clock.now()
                    reduce {
                        OtpSignInState.CodeSent(
                            channel = channel,
                            identifier = identifier,
                            maskedTarget = answer.value.target,
                            codeLength = params.codeLength(channel),
                            expiresAt = now + params.ttl,
                            resendIn = params.resendCooldown,
                            isMock = otp?.isMock(channel) ?: false,
                        )
                    }
                    startTimer(now + params.resendCooldown) { (this as? OtpSignInState.CodeSent)?.copy(resendIn = it) }
                }
                is StapelResult.Err -> {
                    if (leftSignedIn(answer.error, channel, identifier)) return@launch
                    val error = AuthError.of(answer.error)
                    fail(error, channel, identifier) { OtpSignInState.RequestFailed(channel, identifier, error) }
                }
            }
        }
    }

    private fun submit(code: String) {
        val sent = state.value as? OtpSignInState.CodeSent ?: return
        if (sent.verifying) return
        reduce { sent.copy(verifying = true, error = null) }
        launch(KEY_WORK) {
            val proof = true.takeIf { forCurrentAccount }
            val request = suspend {
                when (sent.channel) {
                    OtpChannel.Email -> auth.api.emailVerify(
                        EmailAuthVerify(
                            email = sent.identifier,
                            code = code,
                            attribution = auth.config.attribution(),
                            forCurrentAccount = proof,
                        ),
                    )
                    OtpChannel.Phone -> auth.api.phoneVerify(
                        PhoneAuthVerify(
                            phone = sent.identifier,
                            code = code,
                            attribution = auth.config.attribution(),
                            forCurrentAccount = proof,
                        ),
                    )
                }
            }
            val answer = auth.sessionImpl.signingIn({ asProver(request) }, auth.sessionImpl::complete)
            when (answer) {
                is StapelResult.Ok -> settle(answer.value) { error ->
                    sent.copy(verifying = false, error = error)
                }
                is StapelResult.Err -> {
                    if (leftSignedIn(answer.error, sent.channel, sent.identifier)) {
                        launch(KEY_TIMER) {}
                        return@launch
                    }
                    val error = AuthError.of(answer.error)
                    fail(error, sent.channel, sent.identifier) { sent.copy(verifying = false, error = error) }
                }
            }
        }
    }

    /** Counts down to [end] by one clock, for what is shown and for what [OtpSignInIntent.Resend] accepts. */
    private fun startTimer(end: Instant, tick: OtpSignInState.(Duration) -> OtpSignInState?) {
        launch(KEY_TIMER) {
            while (true) {
                val remaining = (end - auth.clock.now()).coerceAtLeast(Duration.ZERO)
                reduce { tick(remaining) ?: this }
                if (remaining == Duration.ZERO) break
                delay(remaining.coerceAtMost(1.seconds))
            }
        }
    }

    private fun fail(error: AuthError, channel: OtpChannel, identifier: String, otherwise: () -> OtpSignInState) {
        if (error.reason !in LOCKING) return reduce { otherwise() }
        val wait = error.retryAfter
        val until = wait?.let { auth.clock.now() + it }
        reduce { OtpSignInState.Locked(channel, identifier, until, error, wait) }
        if (until == null) launch(KEY_TIMER) {} else startTimer(until) { (this as? OtpSignInState.Locked)?.copy(retryIn = it) }
    }

    override fun challengeState(step: ChallengeStep): OtpSignInState = OtpSignInState.Challenge(step)

    override fun stepOf(state: OtpSignInState): ChallengeStep? = (state as? OtpSignInState.Challenge)?.step

    override fun doneState(outcome: SignInOutcome.Session): OtpSignInState = OtpSignInState.Done(outcome)

    private companion object {
        const val KEY_TIMER = "resend-timer"

        /** Refusals that end in [OtpSignInState.Locked]: the user can only wait (or go back). */
        val LOCKING = setOf(AuthErrorReason.Blocked, AuthErrorReason.AccountLocked, AuthErrorReason.RateLimited)

        /** Used only when capabilities cannot be read; the server still enforces its own values. */
        val FALLBACK_OTP = OtpParameters(
            emailCodeLength = 6,
            phoneCodeLength = 6,
            totpCodeLength = 6,
            ttl = 300.seconds,
            resendCooldown = 60.seconds,
        )
    }
}
