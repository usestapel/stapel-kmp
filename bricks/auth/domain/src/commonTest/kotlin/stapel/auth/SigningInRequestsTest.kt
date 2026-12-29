@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.auth

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.auth.api.AuthApiClient
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.FirstLoginChallengeResponse
import stapel.auth.api.model.FirstLoginChallengeResponseStatus
import stapel.auth.api.model.PasswordChangedResponse
import stapel.auth.api.model.PasswordChangedResponseStatus
import stapel.auth.api.model.PasswordMethod
import stapel.auth.api.model.PasswordMethodMethod
import stapel.auth.api.model.PasswordMethodsResponse
import stapel.auth.api.model.Requires
import stapel.auth.api.model.TOTPChallengeResponse
import stapel.auth.api.model.TOTPChallengeResponseStatus
import stapel.auth.model.OtpChannel
import stapel.auth.model.TotpProof
import stapel.auth.presentation.ChallengeIntent
import stapel.auth.presentation.OtpSignInIntent
import stapel.auth.presentation.OtpSignInPresenter
import stapel.auth.presentation.PasswordRegisterIntent
import stapel.auth.presentation.PasswordRegisterPresenter
import stapel.auth.presentation.PasswordRegistration
import stapel.auth.presentation.PasswordSignInIntent
import stapel.auth.presentation.PasswordSignInPresenter
import stapel.auth.presentation.SetPasswordIntent
import stapel.auth.presentation.SetPasswordPresenter
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.mvi.PresenterContext
import stapel.network.SessionMode
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals

/** Every request that signs somebody in, and the session made of its answer, are one [SessionManager.signingIn]. */
class SigningInRequestsTest {
    private class World(scope: TestScope) {
        val transport = FakeApiTransport()
        val clock = scope.virtualTimeClock()
        private var inside = 0

        /** What happened, "in" or "out" of a sign-in. */
        val seen = mutableListOf<String>()
        private val own = SessionManager(
            SessionDependencies(InMemoryTokenVault(), scope.backgroundScope, clock),
            { RefreshOutcome.Transient("not scripted") }, SessionConfig(mode = SessionMode.BearerTokens),
        )
        val sessions = object : SessionManager by own {
            override suspend fun <T> signingIn(block: suspend () -> T): T {
                inside++
                try {
                    return own.signingIn(block)
                } finally {
                    inside--
                }
            }

            override suspend fun adopt(tokens: TokenPair, kind: SessionKind) {
                note("adopt")
                own.adopt(tokens, kind)
            }
        }
        val auth = StapelAuth(
            AuthApiClient(transport), sessions, StapelCache(StapelCacheConfig(json = WireJson, scope = scope.backgroundScope, clock = clock)),
            scope.backgroundScope, clock = clock,
        )
        val context = PresenterContext(scope.backgroundScope)

        init {
            transport.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities(passwordRegistration = true)) }
        }

        fun note(what: String) {
            seen += "$what ${if (inside > 0) "in" else "out"}"
        }

        fun on(operation: String, answer: FakeAnswer) = transport.on(operation) { answer.also { note("request") } }
    }

    @Test
    fun aSignInAndItsAnswerAreOneBlock() = runTest {
        val done = FakeAnswer.Value(session("u1", AuthResponseStatus.LoggedIn))
        val whole = listOf("request in", "adopt in")

        suspend fun check(name: String, expected: List<String> = whole, act: suspend World.() -> Unit) {
            val w = World(this)
            w.auth.session.restore()
            w.act()
            runCurrent()
            assertEquals(expected, w.seen, name)
        }
        for (channel in OtpChannel.entries) check("a code by $channel") {
            transport.on(Ops.EMAIL_REQUEST) { FakeAnswer.Value(sent) }
            transport.on(Ops.PHONE_REQUEST) { FakeAnswer.Value(sent) }
            on(Ops.EMAIL_VERIFY, done)
            on(Ops.PHONE_VERIFY, done)
            val p = OtpSignInPresenter(auth, context)
            p.dispatch(OtpSignInIntent.RequestCode(channel, if (channel == OtpChannel.Email) "a@example.com" else "+12025550100"))
            runCurrent()
            p.dispatch(OtpSignInIntent.SubmitCode("0000"))
        }
        check("a password") {
            on(Ops.PASSWORD_LOGIN, done)
            PasswordSignInPresenter(auth, context).dispatch(PasswordSignInIntent.SignIn("alice", "pw"))
        }
        check("a second factor") {
            transport.on(Ops.PASSWORD_LOGIN) {
                FakeAnswer.Value(TOTPChallengeResponse(TOTPChallengeResponseStatus.TotpRequired, challengeToken = "ch-1", expiresIn = 300))
            }
            on(Ops.TOTP_VERIFY, done)
            val p = PasswordSignInPresenter(auth, context)
            p.dispatch(PasswordSignInIntent.SignIn("alice", "pw"))
            runCurrent()
            p.dispatch(ChallengeIntent.SubmitTotp(TotpProof.Code("123456")))
        }
        check("a password that must be changed") {
            transport.on(Ops.PASSWORD_LOGIN) {
                FakeAnswer.Value(FirstLoginChallengeResponse(FirstLoginChallengeResponseStatus.FirstLoginRequired, Requires.PasswordChange, "fl-1", 300))
            }
            on(Ops.FORCED_CHANGE, done)
            val p = PasswordSignInPresenter(auth, context)
            p.dispatch(PasswordSignInIntent.SignIn("alice", "pw"))
            runCurrent()
            p.dispatch(ChallengeIntent.SubmitNewPassword("new-password-1"))
        }
        check("a registration") {
            on(Ops.PASSWORD_REGISTER, done)
            val p = PasswordRegisterPresenter(auth, context)
            runCurrent()
            p.dispatch(PasswordRegisterIntent.Register(PasswordRegistration(password = "correct horse", email = "a@example.com")))
        }
        check("a guest") {
            on(Ops.ANONYMOUS, FakeAnswer.Value(session("g1", AuthResponseStatus.LoggedIn, guest = true)))
            auth.session.ensureGuest()
        }
        check("a password set by a code", listOf("adopt out", "request in")) {
            auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
            transport.on("auth_api_v1_password_methods_retrieve") {
                FakeAnswer.Value(PasswordMethodsResponse(listOf(PasswordMethod(PasswordMethodMethod.Email, "a***@example.com")), hasPassword = false))
            }
            transport.on("auth_api_v1_password_change_otp_request_create") { FakeAnswer.Value(sent) }
            on("auth_api_v1_password_change_otp_verify_create", FakeAnswer.Value(PasswordChangedResponse(PasswordChangedResponseStatus.PasswordChanged)))
            val p = SetPasswordPresenter(auth, context)
            p.dispatch(SetPasswordIntent.Start)
            runCurrent()
            p.dispatch(SetPasswordIntent.SendCode(OtpChannel.Email))
            runCurrent()
            p.dispatch(SetPasswordIntent.Submit("1111", "correct horse"))
        }
    }
}
