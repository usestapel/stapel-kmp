package stapel.auth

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
        val f = Fixture(this).start()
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
        assertEquals(SetPasswordState.Done, p.state.value)
        assertEquals<Any?>(PasswordOtpVerify(PasswordOtpMethod.Email, "1111", "correct horse"), f.bodies(verify).last())
    }

    @Test
    fun anAccountWithNoVerifiedContactIsToldSo() = runTest {
        val f = Fixture(this).start()
        f.transport.on(methods) { FakeAnswer.Value(PasswordMethodsResponse(emptyList(), hasPassword = false)) }
        val p = SetPasswordPresenter(f.auth, f.context)
        p.dispatch(SetPasswordIntent.Start)
        runCurrent()
        assertEquals(SetPasswordState.NoContact, p.state.value)
    }

    @Test
    fun capabilitiesSayWhetherThePasswordIsManaged() = runTest {
        val f = Fixture(this)
        assertTrue(assertIs<StapelResult.Ok<AuthCapabilities>>(f.auth.capabilities.get()).value.passwordManagement)
    }

    @Test
    fun theUserCarriesTheContactsToAddAgain() = runTest {
        val f = Fixture(this).start()
        val answer = session("u1", stapel.auth.api.model.AuthResponseStatus.LoggedIn)
        val outcome = f.auth.sessionImpl.adopt(
            answer.copy(user = answer.user.copy(contactsToConfirm = listOf(PasswordOtpMethod.Phone, PasswordOtpMethod.of("pigeon")))),
        )
        assertEquals(listOf(OtpChannel.Phone), outcome.user.contactsToConfirm)
    }
}
