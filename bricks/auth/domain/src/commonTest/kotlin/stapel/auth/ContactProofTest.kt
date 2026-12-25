package stapel.auth

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.auth.api.model.AuthResponse
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.EmailAuthRequest
import stapel.auth.api.model.EmailAuthVerify
import stapel.auth.api.model.LogoutResponse
import stapel.auth.api.model.PhoneAuthRequest
import stapel.auth.api.model.PhoneAuthVerify
import stapel.auth.api.model.User
import stapel.auth.error.AuthErrorReason
import stapel.auth.model.OtpChannel
import stapel.auth.model.RemovedCredential
import stapel.auth.model.SignInOutcome
import stapel.auth.presentation.OtpSignInIntent
import stapel.auth.presentation.OtpSignInPresenter
import stapel.auth.presentation.OtpSignInState
import stapel.result.StapelResult
import stapel.testing.FakeAnswer
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The contract of auth 0.58: proving a contact for the current account, and what a sign-in says it removed. */
@OptIn(ExperimentalCoroutinesApi::class)
class ContactProofTest {
    private val channels = listOf(
        Triple(OtpChannel.Email, Ops.EMAIL_REQUEST, Ops.EMAIL_VERIFY),
        Triple(OtpChannel.Phone, Ops.PHONE_REQUEST, Ops.PHONE_VERIFY),
    )

    private fun flag(body: Any?): Any? {
        val wire = when (body) {
            is EmailAuthRequest -> WireJson.encodeToString(EmailAuthRequest.serializer(), body)
            is EmailAuthVerify -> WireJson.encodeToString(EmailAuthVerify.serializer(), body)
            is PhoneAuthRequest -> WireJson.encodeToString(PhoneAuthRequest.serializer(), body)
            is PhoneAuthVerify -> WireJson.encodeToString(PhoneAuthVerify.serializer(), body)
            else -> error("not a one-time-code body: $body")
        }
        return (Json.parseToJsonElement(wire) as JsonObject)["for_current_account"]
    }

    @Test
    fun aProofForTheCurrentAccountSaysSoOnTheRequestTheResendAndTheCheck() = runTest {
        for ((channel, request, verify) in channels) {
            val f = Fixture(this).start()
            f.transport.on(request) { FakeAnswer.Value(sent) }
            f.transport.on(verify) { refusal("error.400.invalid_code", 400) }
            val p = OtpSignInPresenter(f.auth, f.context)
            p.dispatch(OtpSignInIntent.RequestCode(channel, "a", proveForCurrentAccount = true))
            runCurrent()
            advanceTimeBy(31.seconds)
            p.dispatch(OtpSignInIntent.Resend)
            runCurrent()
            p.dispatch(OtpSignInIntent.SubmitCode("0000"))
            runCurrent()
            val bodies = f.bodies(request) + f.bodies(verify)
            assertEquals(3, bodies.size, "$channel")
            for (body in bodies) assertEquals<Any?>(JsonPrimitive(true), flag(body), "$channel: $body")

            // The purpose belongs to the request that named it, not to the presenter.
            p.dispatch(OtpSignInIntent.EditIdentifier)
            p.dispatch(OtpSignInIntent.RequestCode(channel, "a"))
            runCurrent()
            assertNull(flag(f.bodies(request).last()), "$channel")
        }
    }

    @Test
    fun aProofWithoutASignedInAccountIsRefusedAsUnauthenticated() = runTest {
        val f = Fixture(this).start()
        f.transport.on(Ops.EMAIL_REQUEST) { refusal("error.401.sign_in_required", 401) }
        val p = OtpSignInPresenter(f.auth, f.context)
        p.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Email, "a@example.com", proveForCurrentAccount = true))
        runCurrent()
        assertEquals(AuthErrorReason.Unauthenticated, assertIs<OtpSignInState.RequestFailed>(p.state.value).error.reason)
    }

    @Test
    fun whatTheSignInRemovedIsCarriedAndKeptUntilItIsRead() = runTest {
        val f = Fixture(this).start()
        val answer = session("u1", AuthResponseStatus.LoggedIn)
            .copy(credentialsRemoved = listOf("password"), contactReleasedFromAnotherAccount = true)
        f.transport.on(Ops.EMAIL_REQUEST) { FakeAnswer.Value(sent) }
        f.transport.on(Ops.EMAIL_VERIFY) { FakeAnswer.Value(answer) }
        f.transport.on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
        val p = OtpSignInPresenter(f.auth, f.context)
        p.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Email, "a@example.com"))
        runCurrent()
        p.dispatch(OtpSignInIntent.SubmitCode("0000"))
        runCurrent()
        val outcome = assertIs<OtpSignInState.Done>(p.state.value).outcome
        assertEquals(setOf(RemovedCredential.Password), outcome.removedCredentials)
        assertTrue(outcome.contactReleasedFromAnotherAccount)
        assertEquals(setOf(RemovedCredential.Password), f.auth.removedCredentials.pending.value)
        f.auth.removedCredentials.acknowledge()
        assertTrue(f.auth.removedCredentials.pending.value.isEmpty())

        f.auth.sessionImpl.adopt(answer)
        f.auth.session.logout()
        runCurrent()
        assertTrue(f.auth.removedCredentials.pending.value.isEmpty(), "gone with the session")
    }

    @Test
    fun anOrdinarySignInRemovesNothing() = runTest {
        val f = Fixture(this).start()
        val outcome = assertIs<StapelResult.Ok<SignInOutcome.Session>>(f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))).value
        assertTrue(outcome.removedCredentials.isEmpty())
        assertFalse(outcome.contactReleasedFromAnotherAccount)
        assertTrue(f.auth.removedCredentials.pending.value.isEmpty())
    }

    @Test
    fun capabilitiesCarryTheContactAxes() = runTest {
        for (on in listOf(false, true)) {
            val f = Fixture(this)
            f.transport.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities(delayedContactChange = on, currentAccountProof = on)) }
            val read = assertIs<StapelResult.Ok<stapel.auth.model.AuthCapabilities>>(f.auth.capabilities.get()).value
            assertEquals(on, read.delayedContactChange)
            assertEquals(on, read.currentAccountProof)
        }
    }

    /**
     * The 0.58 contract requires `contacts_to_confirm`, so the generated user does not decode an answer of an older
     * server: this library needs auth 0.58. When this test fails, older servers are accepted again.
     */
    @Test
    fun aUserAsAServerBefore058SendsItDoesNotDecode() {
        val older = """
            {"id":"u1","username":"u-u1","email":"a@example.com","phone":null,"auth_type":"email","is_email_verified":true,
             "is_phone_verified":false,"is_anonymous":false,"is_staff":false,"is_superuser":false,"oauth_provider":null,
             "created_at":"2026-01-01T00:00:00Z","last_login":null}
        """.trimIndent()
        val failure = assertFailsWith<SerializationException> { WireJson.decodeFromString(User.serializer(), older) }
        assertContains(failure.message.orEmpty(), "contacts_to_confirm")
        val current = older.dropLast(1) + ""","contacts_to_confirm":[]}"""
        assertEquals("u1", WireJson.decodeFromString(User.serializer(), current).id)
    }
}
