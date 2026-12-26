package stapel.auth

import stapel.session.TokenPair
import stapel.session.SessionKind
import stapel.auth.error.AuthErrorReason
import stapel.auth.api.model.AuthResponseStatus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.auth.api.model.OtpSentResponse
import stapel.auth.api.model.PasswordChangedResponse
import stapel.auth.api.model.PasswordChangedResponseStatus
import stapel.auth.api.model.PasswordMethod
import stapel.auth.api.model.PasswordMethodMethod
import stapel.auth.api.model.PasswordMethodsResponse
import stapel.auth.api.model.PasswordOtpMethod
import stapel.auth.api.model.PasswordOtpRequest
import stapel.auth.api.model.PasswordOtpVerify
import stapel.auth.model.AuthCapabilities
import stapel.auth.model.OtpChannel
import stapel.auth.model.SignInOutcome
import stapel.auth.presentation.PasswordCodeTarget
import stapel.auth.presentation.SetPasswordIntent
import stapel.auth.presentation.SetPasswordPresenter
import stapel.auth.presentation.SetPasswordState
import stapel.result.StapelResult
import stapel.testing.FakeAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SetPasswordTest {
    private val methods = "auth_api_v1_password_methods_retrieve"
    private val request = "auth_api_v1_password_change_otp_request_create"
    private val verify = "auth_api_v1_password_change_otp_verify_create"

    @Test
    fun aPasswordIsSetByACodeToAVerifiedContact() = runTest {
        val f = signedIn()
        f.transport.on(methods) {
            FakeAnswer.Value(
                PasswordMethodsResponse(
                    listOf(PasswordMethod(PasswordMethodMethod.Password), PasswordMethod(PasswordMethodMethod.Email, "a***@example.com")),
                    hasPassword = false,
                ),
            )
        }
        f.transport.on(request) { FakeAnswer.Value(OtpSentResponse(message = "sent", target = "a***@example.com")) }
        var code = "0000"
        f.transport.on(verify) {
            if (code == "0000") refusal("error.400.invalid_code", 400) else FakeAnswer.Value(PasswordChangedResponse(PasswordChangedResponseStatus.PasswordChanged))
        }
        val p = SetPasswordPresenter(f.auth, f.context)
        p.dispatch(SetPasswordIntent.Start)
        runCurrent()
        assertEquals(listOf(PasswordCodeTarget(OtpChannel.Email, "a***@example.com")), assertIs<SetPasswordState.Choose>(p.state.value).targets)

        p.dispatch(SetPasswordIntent.SendCode(OtpChannel.Email))
        runCurrent()
        assertEquals(4, assertIs<SetPasswordState.CodeSent>(p.state.value).codeLength)
        assertEquals<Any?>(PasswordOtpRequest(PasswordOtpMethod.Email), f.bodies(request).single())

        p.dispatch(SetPasswordIntent.Submit(code, "correct horse"))
        runCurrent()
        assertNotNull(assertIs<SetPasswordState.CodeSent>(p.state.value).error)

        code = "1111"
        p.dispatch(SetPasswordIntent.Submit(code, "correct horse"))
        runCurrent()
        assertEquals<SetPasswordState>(SetPasswordState.Done("u1"), p.state.value)
        assertEquals<Any?>(PasswordOtpVerify(PasswordOtpMethod.Email, "1111", "correct horse"), f.bodies(verify).last())
    }

    @Test
    fun anAccountWithNoVerifiedContactIsToldSo() = runTest {
        val f = signedIn()
        f.transport.on(methods) { FakeAnswer.Value(PasswordMethodsResponse(emptyList(), hasPassword = false)) }
        val p = SetPasswordPresenter(f.auth, f.context)
        p.dispatch(SetPasswordIntent.Start)
        runCurrent()
        assertEquals(SetPasswordState.NoContact, p.state.value)
    }

    private suspend fun TestScope.signedIn(): Fixture = Fixture(this).start().also {
        it.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        runCurrent()
    }

    @Test
    fun withoutPasswordManagementNothingIsSent() = runTest {
        val f = signedIn()
        f.transport.on(Ops.CAPABILITIES) {
            FakeAnswer.Value(capabilities().let { it.copy(password = it.password.copy(management = false)) })
        }
        val p = SetPasswordPresenter(f.auth, f.context)
        p.dispatch(SetPasswordIntent.Start)
        runCurrent()
        assertEquals(AuthErrorReason.Unsupported, assertIs<SetPasswordState.LoadFailed>(p.state.value).error.reason)
        p.dispatch(SetPasswordIntent.SendCode(OtpChannel.Email))
        runCurrent()
        assertEquals(0, f.calls(methods) + f.calls(request))
    }

    @Test
    fun aCodeAskedForByOneAccountIsNotSubmittedByAnother() = runTest {
        val f = signedIn()
        f.transport.on(methods) {
            FakeAnswer.Value(PasswordMethodsResponse(listOf(PasswordMethod(PasswordMethodMethod.Email, "a***@example.com")), hasPassword = false))
        }
        f.transport.on(request) { FakeAnswer.Value(OtpSentResponse(message = "sent", target = "a***@example.com")) }
        f.transport.on(verify) { FakeAnswer.Value(PasswordChangedResponse(PasswordChangedResponseStatus.PasswordChanged)) }
        val p = SetPasswordPresenter(f.auth, f.context)
        p.dispatch(SetPasswordIntent.Start)
        runCurrent()
        p.dispatch(SetPasswordIntent.SendCode(OtpChannel.Email))
        runCurrent()
        assertIs<SetPasswordState.CodeSent>(p.state.value)

        f.transport.on(Ops.ME) { FakeAnswer.Value(user("u2")) }
        f.sessions.adopt(TokenPair(jwt("u2"), "r-u2"), SessionKind.Authenticated)
        p.dispatch(SetPasswordIntent.Submit("1111", "correct horse"))
        runCurrent()
        assertEquals(0, f.calls(verify))
        assertEquals<SetPasswordState>(SetPasswordState.Loading, p.state.value)
    }

    @Test
    fun capabilitiesSayWhetherThePasswordIsManaged() = runTest {
        val f = Fixture(this)
        assertTrue(assertIs<StapelResult.Ok<AuthCapabilities>>(f.auth.capabilities.get()).value.passwordManagement)
    }

    @Test
    fun theUserCarriesTheContactsToAddAgain() = runTest {
        val f = Fixture(this).start()
        val answer = session("u1", AuthResponseStatus.LoggedIn)
        val outcome = f.auth.sessionImpl.adopt(
            answer.copy(user = answer.user.copy(contactsToConfirm = listOf(PasswordOtpMethod.Phone, PasswordOtpMethod.of("pigeon")))),
        )
        assertEquals(listOf(OtpChannel.Phone), assertIs<StapelResult.Ok<SignInOutcome.Session>>(outcome).value.user.contactsToConfirm)
    }
}
