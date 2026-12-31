package stapel.network

import kotlinx.coroutines.test.runTest
import stapel.result.ErrorCode
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TimeoutPhase
import stapel.result.TransportFailure
import stapel.testing.FakeTransport
import stapel.wire.AuthRequirement
import stapel.wire.BodyEncoding
import stapel.wire.OperationCall
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

/** What a 401 does to a call that carried a credential: the code decides, and a refused proof is sent once. */
class Refused401Test {
    private val wire = FakeTransport()
    private val session = FakeAuthenticator()

    private fun signIn(auth: AuthRequirement, checksProof: Boolean = true) = spec<OtpRequest, Me>(
        id = "sign_in", method = "POST", path = "/auth/api/v1/sign-in/", auth = auth, bodyEncoding = BodyEncoding.Json,
        body = OtpRequest.serializer(), success = mapOf(200 to Me.serializer()), checksProof = checksProof,
    )

    private suspend fun call(auth: AuthRequirement, checksProof: Boolean = true, plugins: List<NetworkPlugin> = emptyList()) =
        StapelTransport(deps(), authenticator = session, plugins = plugins, transport = wire)
            .execute(signIn(auth, checksProof), OperationCall(body = OtpRequest("0000")))

    private fun assertRefusedOnce(code: String, result: StapelResult<Me, TestError>) {
        val error = assertIs<StapelResult.Err<TestError>>(result).error
        assertEquals(ErrorCode(code), error.code, "the server's own code")
        assertIs<TransportFailure.Unauthenticated>(assertIs<TestError.Transport>(error).failure)
        assertEquals(1, wire.requests.size, "sent once")
        assertEquals(0, session.refreshes, "the session was not touched")
        assertEquals("A", session.token)
    }

    @Test
    fun refusedCredentialsAreSentOnceByAVisitorsOperation() = runTest {
        wire.enqueueEnvelope(401, "error.401.invalid_credentials")
        assertRefusedOnce("error.401.invalid_credentials", call(AuthRequirement.Optional))
    }

    @Test
    fun refusedCredentialsAreSentOnceByAProtectedOperationMarkedOrNot() = runTest {
        wire.enqueueEnvelope(401, "error.401.invalid_credentials")
        assertRefusedOnce("error.401.invalid_credentials", call(AuthRequirement.Required, checksProof = false))
    }

    @Test
    fun aProofRefusedWithAnUnknownCodeIsSentOnce() = runTest {
        wire.enqueueEnvelope(401, "error.401.something_new")
        assertRefusedOnce("error.401.something_new", call(AuthRequirement.Required))
    }

    @Test
    fun aProofAnswered401WithoutAnEnvelopeIsSentOnce() = runTest {
        wire.enqueue(401, "<html>")
        assertRefusedOnce("stapel.http.401", call(AuthRequirement.Optional))
    }

    @Test
    fun aPlugInIsNotAskedToRepeatARefusedProof() = runTest {
        val eager = object : NetworkPlugin {
            override val id = "eager"

            override suspend fun recover(context: RequestContext, error: StapelError): Recovery = Recovery.Retry {}
        }
        wire.enqueueEnvelope(401, "error.401.invalid_credentials")
        assertRefusedOnce("error.401.invalid_credentials", call(AuthRequirement.Optional, plugins = listOf(eager)))
    }

    /** The server checks the credential before the proof, so nothing was spent. */
    @Test
    fun aDeadCredentialIsRenewedAndTheProofGoesAgainOnce() = runTest {
        for (code in listOf("error.401.unauthorized", "error.401.sign_in_required")) {
            session.token = "A"
            wire.enqueueEnvelope(401, code)
            wire.enqueue(200, """{"id":"u1"}""")
            assertIs<StapelResult.Ok<Me>>(call(AuthRequirement.Optional))
        }
        assertEquals(2, session.refreshes)
        assertEquals(listOf("Bearer A", "Bearer B", "Bearer A", "Bearer B"), wire.requests.map { it.header("Authorization") })
    }

    @Test
    fun anOrdinaryCallIsRenewedWhateverTheUnknownAnswer() = runTest {
        wire.enqueue(401, "")
        wire.enqueue(200, """{"id":"u1"}""")
        assertIs<StapelResult.Ok<Me>>(call(AuthRequirement.Required, checksProof = false))
        wire.enqueueEnvelope(401, "error.401.something_new")
        wire.enqueue(200, """{"id":"u1"}""")
        assertIs<StapelResult.Ok<Me>>(call(AuthRequirement.Required, checksProof = false))
        assertEquals(4, wire.requests.size)
        assertEquals(2, session.refreshes)
    }

    /** A link's one-time token in a `GET`: the server may have used it up before the answer was lost. */
    private fun openLink(checksProof: Boolean = true) = spec<Unit, Me>(
        id = "open_link", path = "/auth/api/v1/link/", auth = AuthRequirement.Optional, success = mapOf(200 to Me.serializer()),
        checksProof = checksProof,
    )

    private suspend fun open(checksProof: Boolean = true) =
        StapelTransport(deps(), authenticator = session, transport = wire).execute(openLink(checksProof), OperationCall())

    private suspend fun lost(): TransportFailure {
        val sent = wire.requests.size
        val error = assertIs<StapelResult.Err<TestError>>(open()).error
        assertEquals(sent + 1, wire.requests.size, "sent once")
        assertEquals(0, session.refreshes)
        return assertIs<TestError.Transport>(error).failure
    }

    @Test
    fun aProofWhoseAnswerWasLostIsNotSentAgainAndIsNotCalledRefused() = runTest {
        wire.enqueueFailure(TransportFailure.Timeout(TimeoutPhase.Socket), requestSent = true)
        assertIs<TransportFailure.Timeout>(lost())
        wire.enqueueFailure(TransportFailure.ConnectionFailed("reset"), requestSent = true)
        assertIs<TransportFailure.ConnectionFailed>(lost())
        wire.enqueue(503, "")
        assertIs<TransportFailure.Unavailable>(lost())
        wire.enqueueJson(429, """{"localizable_error":"error.429.rate_limit","params":{"retry_after":1}}""")
        assertEquals(1.seconds, assertIs<TransportFailure.RateLimited>(lost()).retryAfter)
    }

    @Test
    fun aProofThatSurelyNeverLeftIsSentAgain() = runTest {
        wire.enqueueFailure(TransportFailure.ConnectionFailed("refused"), requestSent = false)
        wire.enqueue(200, """{"id":"u1"}""")
        assertIs<StapelResult.Ok<Me>>(open())
        assertEquals(2, wire.requests.size)
    }

    @Test
    fun anOrdinaryReadWhoseAnswerWasLostIsStillSentAgain() = runTest {
        wire.enqueueFailure(TransportFailure.Timeout(TimeoutPhase.Socket), requestSent = true)
        wire.enqueue(200, """{"id":"u1"}""")
        assertIs<StapelResult.Ok<Me>>(open(checksProof = false))
        assertEquals(2, wire.requests.size)
    }
}
