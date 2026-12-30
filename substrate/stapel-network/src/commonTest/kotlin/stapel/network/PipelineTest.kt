@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import stapel.result.ErrorCode
import stapel.result.StapelResult
import stapel.result.TimeoutPhase
import stapel.result.TransportFailure
import stapel.network.di.apiOrigins
import stapel.runtime.Connectivity
import stapel.runtime.NetworkStatus
import stapel.testing.FakeTransport
import stapel.wire.AuthRequirement
import stapel.wire.CallWorkspace
import stapel.wire.DeferredWrite
import stapel.network.internal.causeOf
import stapel.network.internal.loggableText
import stapel.runtime.LogLevel
import stapel.wire.OperationCall
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Gate G-N2: the pipeline's semantics over a fake wire. */
class PipelineTest {
    private val wire = FakeTransport()

    private fun transport(
        authenticator: RequestAuthenticator = FakeAuthenticator(),
        verification: VerificationHandler? = null,
        plugins: List<NetworkPlugin> = emptyList(),
        config: NetworkConfig = NetworkConfig(),
        connectivity: Connectivity? = null,
    ) = StapelTransport(deps(connectivity = connectivity), config, authenticator, verification, plugins, wire)

    private fun TestError.failure(): TransportFailure = (this as TestError.Transport).failure

    // Success, headers ----------------------------------------------------------------------

    @Test
    fun successDecodesAndSendsTheBearerAndDefaults() = runTest {
        wire.enqueue(200, """{"id":"u1","name":"Ann","extra":1}""")
        val result = transport().execute(getMe, OperationCall())
        assertEquals(StapelResult.Ok(Me("u1", "Ann")), result)
        val sent = wire.requests.single()
        assertEquals("https://api.example.com/auth/api/v1/me/", sent.url)
        assertEquals("Bearer A", sent.header("Authorization"))
        assertEquals("application/json", sent.header("Accept"))
        assertEquals(FIRST_ID, sent.header("X-Request-ID"))
        assertEquals(testClient.userAgent, sent.header("User-Agent"))
        assertEquals("\"Android\"", sent.header("Sec-CH-UA-Platform"))
        assertNull(sent.header("Cookie"))
    }

    @Test
    fun requiredOperationWithoutSessionFailsLocally() = runTest {
        val result = transport(FakeAuthenticator(token = null)).execute(getMe, OperationCall())
        assertIs<TransportFailure.Unauthenticated>((result as StapelResult.Err).error.failure())
        assertTrue(wire.requests.isEmpty(), "no request may leave without a session")
    }

    @Test
    fun noneOperationNeverCarriesAToken() = runTest {
        wire.enqueue(200, """{"id":"s"}""")
        val site = spec<Unit, Me>(id = "site", path = "/auth/api/v1/site/", auth = AuthRequirement.None, success = mapOf(200 to Me.serializer()))
        transport().execute(site, OperationCall())
        assertNull(wire.requests.single().header("Authorization"))
    }

    @Test
    fun undecodableSuccessIsAContractViolation() = runTest {
        wire.enqueue(200, """{"name":"no id"}""")
        val error = (transport().execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.ContractViolation>(error)
        assertEquals("auth_me", error.operationId)
    }

    @Test
    fun aMultipartCallHandsItsProgressListenerToTheWire() = runTest {
        wire.enqueue(200, """{"id":"u1"}""")
        val upload = spec<Unit, Me>(
            id = "upload", method = "POST", path = "/cdn/api/v1/upload/", bodyEncoding = stapel.wire.BodyEncoding.Multipart,
            success = mapOf(200 to Me.serializer()),
        )
        val seen = mutableListOf<Pair<Long, Long?>>()
        val file = stapel.wire.FilePart("a.png", "image/png", 3) { kotlinx.io.Buffer().apply { write(byteArrayOf(1, 2, 3)) } }
        val call = OperationCall<Unit>(parts = listOf(stapel.wire.FormPart.File("file", file)), onProgress = { sent, total -> seen += sent to total })
        assertIs<StapelResult.Ok<Me>>(transport().execute(upload, call))
        val listener = assertNotNull(wire.requests.single().onUpload, "the call's onProgress must reach the transport")
        listener(3L, 3L)
        assertEquals(listOf<Pair<Long, Long?>>(3L to 3L), seen)
        // A call without a listener sends none.
        wire.enqueue(200, """{"id":"u1"}""")
        transport().execute(upload, OperationCall<Unit>(parts = listOf(stapel.wire.FormPart.File("file", file))))
        assertNull(wire.requests.last().onUpload)
    }

    // Refresh (recover once) -----------------------------------------------------------------

    @Test
    fun unauthorizedRefreshesOnceAndRetriesOnceWithTheNewToken() = runTest {
        val auth = FakeAuthenticator()
        wire.enqueueEnvelope(401, "error.401.unauthorized", error = "text", language = "en")
        wire.enqueue(200, """{"id":"u1"}""")
        val result = transport(auth).execute(getMe, OperationCall())
        assertIs<StapelResult.Ok<Me>>(result)
        assertEquals(1, auth.refreshes)
        assertEquals(listOf<String?>("A"), auth.failedTokens)
        assertEquals(listOf("Bearer A", "Bearer B"), wire.requests.map { it.header("Authorization") })
        assertEquals(listOf(FIRST_ID, FIRST_ID), wire.requests.map { it.header("X-Request-ID") }, "one logical call, one request id")
    }

    @Test
    fun aCookieSessionSendsNoHeaderAndRefreshesNamingItsRotation() = runTest {
        var rotation = 3L
        val auth = object : RequestAuthenticator {
            val failed = mutableListOf<String?>()

            override suspend fun accessToken(): String? = null

            override suspend fun credential(): SessionCredential = SessionCredential.Cookies(rotation)

            override suspend fun refresh(failedToken: String?): RefreshVerdict {
                failed += failedToken
                rotation++
                return RefreshVerdict.Refreshed(SessionCredential.Cookies(rotation).stamp)
            }
        }
        wire.enqueueEnvelope(401, "error.401.unauthorized", error = "text", language = "en")
        wire.enqueue(200, """{"id":"u1"}""")
        val result = transport(auth).execute(getMe, OperationCall())
        assertIs<StapelResult.Ok<Me>>(result, "a Required call goes out with a cookie session although no token exists")
        assertEquals(listOf<String?>("cookies#3"), auth.failed)
        assertEquals(listOf<String?>(null, null), wire.requests.map { it.header("Authorization") }, "the browser carries the cookie")
    }

    @Test
    fun aSecond401IsReturnedNotLooped() = runTest {
        val auth = FakeAuthenticator()
        wire.enqueueEnvelope(401, "error.401.unauthorized", error = "text", language = "en")
        wire.enqueueEnvelope(401, "error.401.unauthorized", error = "text", language = "en")
        val error = (transport(auth).execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.Unauthenticated>(error)
        assertEquals(ErrorCode("error.401.unauthorized"), error.code)
        assertEquals(1, auth.refreshes)
        assertEquals(2, wire.requests.size)
    }

    @Test
    fun refreshWithoutVerdictIsTransientNotSignedOut() = runTest {
        val auth = FakeAuthenticator().apply { verdict = { RefreshVerdict.Unavailable } }
        wire.enqueueEnvelope(401, "error.401.unauthorized", error = "text", language = "en")
        val error = (transport(auth).execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.ConnectionFailed>(error)
        assertEquals(1, wire.requests.size)
    }

    @Test
    fun aRefreshTheServerAnsweredFailsWithItsAnswerNotAsTheConnection() = runTest {
        val throttled = TransportFailure.RateLimited(7.seconds, stapel.result.ErrorEnvelope(ErrorCode("error.429.test"), 429))
        val auth = FakeAuthenticator().apply { verdict = { RefreshVerdict.Deferred(throttled) } }
        wire.enqueueEnvelope(401, "error.401.unauthorized", error = "text", language = "en")
        val error = (transport(auth).execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertEquals(throttled, error)
        assertEquals(1, wire.requests.size, "no replay without a new token")
    }

    /** A wrong refresh address answers 404: read as the call's own, a screen says the thing it asked for does not exist. */
    @Test
    fun aRefusalOfTheRefreshIsNotTheCallsOwnAnswer() = runTest {
        for (status in listOf(404, 400, 403)) {
            val refused = TransportFailure.HttpStatus(stapel.result.ErrorEnvelope(ErrorCode("error.$status.test"), status))
            val auth = FakeAuthenticator().apply { verdict = { RefreshVerdict.Deferred(refused) } }
            wire.enqueueEnvelope(401, "error.401.unauthorized", error = "text", language = "en")
            val error = (transport(auth).execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
            assertTrue("$status" in assertIs<TransportFailure.Unexpected>(error, "the call reads as a $status").detail)
        }
    }

    @Test
    fun endedSessionIsUnauthenticated() = runTest {
        val auth = FakeAuthenticator().apply { verdict = { RefreshVerdict.SessionEnded } }
        wire.enqueueEnvelope(401, "error.401.unauthorized", error = "text", language = "en")
        val error = (transport(auth).execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.Unauthenticated>(error)
    }

    @Test
    fun a401WithoutATokenDoesNotRefresh() = runTest {
        val auth = FakeAuthenticator(token = null)
        wire.enqueueEnvelope(401, "error.401.unauthorized", error = "text", language = "en")
        transport(auth).execute(requestOtp, OperationCall(body = OtpRequest("+1")))
        assertEquals(0, auth.refreshes)
    }

    // Step-up --------------------------------------------------------------------------------

    private val challengeBody =
        """{"localizable_error":"error.403.verification_required","error":"Additional verification required","verification":{"challenge_id":"chg_1","scope":"password_change","factors":["totp","email_otp"],"expires_at":1}}"""

    @Test
    fun stepUpChallengeIsResolvedOnceAndRetriedWithTheGrant() = runTest {
        val seen = mutableListOf<String>()
        wire.enqueue(403, challengeBody)
        wire.enqueue(200, """{"id":"u1"}""")
        val result = transport(verification = { challenge, op ->
            seen += "${challenge.challengeId} ${challenge.scope} ${challenge.factors} $op"
            VerificationOutcome.Verified("grant-1")
        }).execute(getMe, OperationCall())
        assertIs<StapelResult.Ok<Me>>(result)
        assertEquals(listOf("chg_1 password_change [totp, email_otp] auth_me"), seen)
        assertNull(wire.requests[0].header("X-Verification-Token"))
        assertEquals("grant-1", wire.requests[1].header("X-Verification-Token"))
    }

    @Test
    fun declinedOrRepeatedChallengeIsReturned() = runTest {
        var calls = 0
        wire.enqueue(403, challengeBody)
        wire.enqueue(403, challengeBody)
        val error = (transport(verification = { _, _ -> calls++; VerificationOutcome.Verified(null) }).execute(getMe, OperationCall()) as StapelResult.Err)
            .error.failure()
        assertIs<TransportFailure.VerificationRequired>(error)
        assertEquals(1, calls, "a recovery fires at most once per logical call")
        assertEquals(2, wire.requests.size)
    }

    @Test
    fun enrollmentRequiredIsADomainRefusalNotAChallenge() = runTest {
        wire.enqueue(403, """{"localizable_error":"error.403.verification_enrollment_required","verification":{"scope":"x","factors":["totp"],"enroll":true}}""")
        var calls = 0
        val error = (transport(verification = { _, _ -> calls++; VerificationOutcome.Declined }).execute(getMe, OperationCall()) as StapelResult.Err).error
        assertIs<TestError.Domain>(error)
        assertEquals(0, calls)
    }

    // Plug-ins -------------------------------------------------------------------------------

    @Test
    fun aPluginRecoversAtMostOncePerCall() = runTest {
        var asked = 0
        val plugin = object : NetworkPlugin {
            override val id = "test.once"

            override suspend fun recover(context: RequestContext, error: stapel.result.StapelError): Recovery {
                asked++
                return Recovery.Retry { it.setHeader("X-Test", "retry") }
            }
        }
        wire.enqueueEnvelope(400, "error.400.something", error = "text", language = "en")
        wire.enqueueEnvelope(400, "error.400.something", error = "text", language = "en")
        val error = (transport(plugins = listOf(plugin)).execute(getMe, OperationCall()) as StapelResult.Err).error
        assertIs<TestError.Domain>(error)
        assertEquals(1, asked)
        assertEquals(listOf(null, "retry"), wire.requests.map { it.header("X-Test") })
    }

    @Test
    fun setBodyFieldAddsToAJsonObjectBody() = runTest {
        val plugin = object : NetworkPlugin {
            override val id = "test.field"

            override suspend fun recover(context: RequestContext, error: stapel.result.StapelError) =
                Recovery.Retry { assertTrue(it.setBodyField("captcha_token", "tok")) }
        }
        wire.enqueueEnvelope(400, "error.400.captcha_required", error = "text", language = "en")
        wire.enqueue(204)
        transport(plugins = listOf(plugin)).execute(requestOtp, OperationCall(body = OtpRequest("+1")))
        assertEquals("""{"phone":"+1"}""", (wire.requests[0].body as WireBody.Bytes).text())
        assertEquals("""{"phone":"+1","captcha_token":"tok"}""", (wire.requests[1].body as WireBody.Bytes).text())
    }

    // Workspace header -----------------------------------------------------------------------

    private suspend fun workspaceCall(workspace: ActiveWorkspace, call: OperationCall<Unit> = OperationCall()) {
        wire.enqueue(200, """{"id":"u1","name":"Ann"}""")
        transport(plugins = listOf(WorkspaceHeaderPlugin(workspace, apiOrigins(testEnvironment())))).execute(getMe, call)
    }

    @Test
    fun theWorkspaceHeaderIsSetFromTheProvider() = runTest {
        workspaceCall(ActiveWorkspace { "w-1" })
        assertEquals("w-1", wire.requests.single().header("X-Workspace-Id"))
    }

    @Test
    fun aHeaderTheCallSetItselfWinsOverTheProvider() = runTest {
        workspaceCall(ActiveWorkspace { "w-1" }, OperationCall(headers = listOf("X-Workspace-Id" to "explicit")))
        assertEquals("explicit", wire.requests.single().header("X-Workspace-Id"))
    }

    @Test
    fun noSelectionSendsNoHeader() = runTest {
        workspaceCall(ActiveWorkspace { null })
        assertNull(wire.requests.single().header("X-Workspace-Id"))
    }

    @Test
    fun theProviderIsReadPerRequestSoASwitchTakesEffectOnTheNextCall() = runTest {
        var selected: String? = "w-1"
        val t = transport(plugins = listOf(WorkspaceHeaderPlugin(ActiveWorkspace { selected }, apiOrigins(testEnvironment()), "X-Org")))
        repeat(3) { wire.enqueue(200, """{"id":"u1","name":"Ann"}""") }
        t.execute(getMe, OperationCall())
        selected = "w-2"
        t.execute(getMe, OperationCall())
        selected = null
        t.execute(getMe, OperationCall())
        assertEquals(listOf("w-1", "w-2", null), wire.requests.map { it.header("X-Org") })
        assertNull(wire.requests.first().header("X-Workspace-Id"))
    }

    @Test
    fun theWorkspaceHeaderNeverReachesAHostOutsideTheAllowList() = runTest {
        // An absolute URL aimed elsewhere (the pipeline builds URLs from the environment today; a future caller may not).
        val plugin = WorkspaceHeaderPlugin(ActiveWorkspace { "w-1" }, CredentialOrigins(setOf("https://api.example.com")))
        fun context(url: String) = object : RequestContext {
            val headers = mutableMapOf<String, String>()
            override val operation get() = getMe
            override val callId = "c"
            override val attempt = 1
            override val attributes = mutableMapOf<String, Any>()
            override val url = url
            override fun header(name: String) = headers[name]
            override fun setHeader(name: String, value: String) { headers[name] = value }
            override fun removeHeader(name: String) { headers.remove(name) }
            override fun setBodyField(name: String, value: String) = false
        }
        for (foreign in listOf("https://evil.example.org/me", "https://api.example.com.evil.org/me", "http://api.example.com/me", "https://api.example.com@evil.org/me", "https://api.example.com:8443/me", "https://evil.example\\@api.example.com/me")) {
            val c = context(foreign)
            plugin.begin(c)
            assertNull(c.header("X-Workspace-Id"), "the header went to $foreign")
        }
        for (own in listOf("https://api.example.com/auth/api/v1/me/", "HTTPS://API.EXAMPLE.COM/x?y=1")) {
            val c = context(own)
            plugin.begin(c)
            assertEquals("w-1", c.header("X-Workspace-Id"), "the header is missing for $own")
        }
    }

    @Test
    fun theWorkspaceHeaderOfTheModuleDefaultIsLimitedToTheEnvironmentsEndpoints() = runTest {
        // The pipeline's URLs are the environment's: the default allow-list admits exactly them.
        val t = transport(plugins = listOf(WorkspaceHeaderPlugin(ActiveWorkspace { "w-1" }, apiOrigins(testEnvironment()))))
        wire.enqueue(200, """{"id":"u1","name":"Ann"}""")
        t.execute(getMe, OperationCall())
        assertEquals("w-1", wire.requests.single().header("X-Workspace-Id"))
    }

    /** The workspace selected when the call is made is the call's, whatever is selected while it runs. */
    @Test
    fun aSwitchWhileTheCredentialIsWaitedForDoesNotReachTheCall() = runTest {
        for ((before, after) in listOf("a" to "b", null to "b", "a" to null)) {
            var selected: String? = before
            val gate = CompletableDeferred<Unit>()
            val inner = FakeAuthenticator()
            val slow = object : RequestAuthenticator by inner {
                override suspend fun credential(): SessionCredential? {
                    gate.await()
                    return inner.credential()
                }
            }
            wire.enqueue(200, """{"id":"u1","name":"Ann"}""")
            val call = async { transport(slow, plugins = listOf(workspaceHeader { selected })).execute(getMe, OperationCall()) }
            runCurrent()
            selected = after
            gate.complete(Unit)
            call.await()
            assertEquals(before, wire.requests.last().header("X-Workspace-Id"), "made in $before, sent while in $after")
        }
    }

    @Test
    fun aReplayAfterARefreshKeepsTheWorkspaceOfTheCall() = runTest {
        for (before in listOf("a", null)) {
            var selected: String? = before
            val inner = FakeAuthenticator()
            val refreshing = object : RequestAuthenticator by inner {
                override suspend fun refresh(failed: SessionCredential): RefreshVerdict = inner.refresh(failed).also { selected = "b" }
            }
            wire.enqueue(401, "{}")
            wire.enqueue(200, """{"id":"u1","name":"Ann"}""")
            assertIs<StapelResult.Ok<*>>(transport(refreshing, plugins = listOf(workspaceHeader { selected })).execute(getMe, OperationCall()))
            assertEquals(listOf<String?>(before, before), wire.requests.takeLast(2).map { it.header("X-Workspace-Id") })
            assertEquals("b", selected)
        }
    }

    @Test
    fun aRetryOfACallMadeWithoutASelectionStillCarriesNone() = runTest {
        var selected: String? = null
        val retrying = object : NetworkPlugin {
            override val id = "test.retry"

            override suspend fun recover(context: RequestContext, error: stapel.result.StapelError): Recovery {
                selected = "b"
                return Recovery.Retry()
            }
        }
        wire.enqueue(400, "{}")
        wire.enqueue(200, """{"id":"u1","name":"Ann"}""")
        transport(plugins = listOf(workspaceHeader { selected }, retrying)).execute(getMe, OperationCall())
        assertEquals(listOf<String?>(null, null), wire.requests.map { it.header("X-Workspace-Id") })
    }

    @Test
    fun aDeferredWriteIsSentAsTheWorkspaceItWasMadeIn() = runTest {
        val t = transport(plugins = listOf(workspaceHeader { "b" }))
        repeat(3) { wire.enqueue(200, """{"id":"u1","name":"Ann"}""") }
        for (made in listOf("a", null)) {
            val write = object : DeferredWrite {
                override val accountId = null
                override val workspaceId = made
            }
            write.deliver { t.execute(getMe, OperationCall()) }
        }
        withContext(CallWorkspace("a")) { t.execute(getMe, OperationCall(headers = listOf("X-Workspace-Id" to "explicit"))) }
        assertEquals(listOf("a", null, "explicit"), wire.requests.map { it.header("X-Workspace-Id") })
    }

    private fun workspaceHeader(selected: () -> String?) = WorkspaceHeaderPlugin(ActiveWorkspace { selected() }, apiOrigins(testEnvironment()))

    // Envelope decoding ----------------------------------------------------------------------

    @Test
    fun envelopeIsDecodedIncludingLegacyLanguageAndRequestId() = runTest {
        wire.enqueue(400, """{"localizable_error":"error.400.invalid_code","error":"Неверный код","language":"ru","params":{"attempts_remaining":2,"nested":{"a":1}}}""", listOf("X-Request-ID" to "srv-9"))
        val error = (transport().execute(getMe, OperationCall()) as StapelResult.Err).error as TestError.Domain
        val envelope = error.envelope
        assertEquals("error.400.invalid_code", envelope.code.value)
        assertEquals("Неверный код", envelope.serverText)
        assertEquals("ru", envelope.serverLanguage)
        assertEquals("2", envelope.params["attempts_remaining"])
        assertEquals("""{"a":1}""", envelope.params["nested"])
        assertEquals("srv-9", envelope.requestId)
    }

    @Test
    fun htmlOrEmptyBodyIsTheSynthesizedStatusCode() = runTest {
        wire.enqueue(404, "<html>nginx</html>")
        val error = (transport().execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.HttpStatus>(error)
        assertEquals("stapel.http.404", error.code.value)
        assertEquals(FIRST_ID, error.envelope.requestId, "the sent request id stands in when the server echoes none")
    }

    @Test
    fun rateLimitTakesParamsBeforeTheHeader() = runTest {
        wire.enqueueJson(429, """{"localizable_error":"error.429.rate_limit","error":"text","error_language":"en","params":{"retry_after":120,"retry_after_minutes":2}}""")
        val error = (transport(config = NetworkConfig(retry = RetryPolicy.None)).execute(getMe, OperationCall()) as StapelResult.Err)
            .error.failure()
        assertIs<TransportFailure.RateLimited>(error)
        assertEquals(120.seconds, error.retryAfter)
    }

    @Test
    fun aCodeTheOperationBindsIsItsDomainErrorEvenAt429And5xx() = runTest {
        val body = """{"localizable_error":"error.429.rate_limit","error":"text","error_language":"en","params":{"retry_after":30,"retry_after_display":"0:30","retry_after_minutes":1}}"""
        wire.enqueueJson(429, body)
        val limited = (transport().execute(getMeBound, OperationCall()) as StapelResult.Err).error
        assertIs<TestError.Domain>(limited)
        assertEquals("error.429.rate_limit", limited.code.value)
        assertEquals("0:30", limited.params["retry_after_display"])
        assertEquals(1, wire.requests.size, "a bound 429 is not retried as a transport rate limit")

        wire.enqueueJson(503, """{"localizable_error":"error.503.maintenance","error":"text","error_language":"en","params":{}}""")
        assertIs<TestError.Domain>((transport().execute(getMeBound, OperationCall()) as StapelResult.Err).error)
        assertEquals(2, wire.requests.size, "a bound 503 is not retried as unavailable")

        // A code the table does not bind keeps the transport mapping.
        wire.enqueueJson(429, body.replace("error.429.rate_limit", "error.429.other"))
        val other = (transport(config = NetworkConfig(retry = RetryPolicy.None)).execute(getMeBound, OperationCall()) as StapelResult.Err).error
        assertIs<TransportFailure.RateLimited>(other.failure())
    }

    @Test
    fun redirectIsNotFollowedAndIsAFailure() = runTest {
        wire.enqueue(302, "", listOf("Location" to "https://login.example.com/"))
        val result = transport().execute(getMe, OperationCall())
        assertIs<StapelResult.Err<TestError>>(result)
        assertEquals(1, wire.requests.size)
    }

    // Retry matrix ---------------------------------------------------------------------------

    @Test
    fun queryRetriesTransportFaultsAndUnavailable() = runTest {
        wire.enqueueFailure(TransportFailure.Timeout(TimeoutPhase.Socket), requestSent = true)
        wire.enqueue(503, "")
        wire.enqueue(200, """{"id":"u1"}""")
        assertIs<StapelResult.Ok<Me>>(transport().execute(getMe, OperationCall()))
        assertEquals(3, wire.requests.size)
        assertEquals(setOf(FIRST_ID), wire.requests.map { it.header("X-Request-ID") }.toSet())
    }

    @Test
    fun retriesStopAtMaxAttempts() = runTest {
        wire.fallback = { WireOutcome.Response(503, emptyList(), ByteArray(0)) }
        val error = (transport().execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.Unavailable>(error)
        assertEquals(3, wire.requests.size)
    }

    @Test
    fun mutationIsNotResentOnceItMayHaveArrived() = runTest {
        wire.enqueueFailure(TransportFailure.ConnectionFailed("reset"), requestSent = true)
        val error = (transport().execute(requestOtp, OperationCall(body = OtpRequest("+1"))) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.ConnectionFailed>(error)
        assertEquals(1, wire.requests.size)
    }

    @Test
    fun mutationIsResentWhenItProvablyNeverLeft() = runTest {
        wire.enqueueFailure(TransportFailure.ConnectionFailed("refused"), requestSent = false)
        wire.enqueue(204)
        assertIs<StapelResult.Ok<Unit>>(transport().execute(requestOtp, OperationCall(body = OtpRequest("+1"))))
        assertEquals(2, wire.requests.size)
    }

    @Test
    fun mutationIsNotResentOn503() = runTest {
        wire.enqueue(503, "")
        transport().execute(requestOtp, OperationCall(body = OtpRequest("+1")))
        assertEquals(1, wire.requests.size)
    }

    @Test
    fun pinMismatchIsNeverRetried() = runTest {
        wire.enqueueFailure(TransportFailure.TlsRejected(pinMismatch = true), requestSent = false)
        val error = (transport().execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.TlsRejected>(error)
        assertEquals(1, wire.requests.size)
    }

    @Test
    fun shortRateLimitIsWaitedOutForQueriesOnly() = runTest {
        wire.enqueueJson(429, """{"localizable_error":"error.429.rate_limit","error":"text","error_language":"en","params":{"retry_after":2}}""")
        wire.enqueue(200, """{"id":"u1"}""")
        assertIs<StapelResult.Ok<Me>>(transport().execute(getMe, OperationCall()))
        wire.enqueueJson(429, """{"localizable_error":"error.429.rate_limit","error":"text","error_language":"en","params":{"retry_after":60}}""")
        assertIs<StapelResult.Err<TestError>>(transport().execute(getMe, OperationCall()))
        assertEquals(3, wire.requests.size, "a long wait is not honoured automatically")
    }

    @Test
    fun recoveriesDoNotConsumeTransportAttempts() = runTest {
        wire.enqueueEnvelope(401, "error.401.unauthorized", error = "text", language = "en")
        wire.enqueue(503, "")
        wire.enqueue(503, "")
        wire.enqueue(200, """{"id":"u1"}""")
        assertIs<StapelResult.Ok<Me>>(transport().execute(getMe, OperationCall()))
        assertEquals(4, wire.requests.size)
    }

    @Test
    fun offlineShortCircuitsWithoutSending() = runTest {
        val connectivity = object : Connectivity {
            val reports = mutableListOf<String>()
            override val status: StateFlow<NetworkStatus> = MutableStateFlow(NetworkStatus.Offline)

            override fun reportReachable() {
                reports += "up"
            }

            override fun reportUnreachable() {
                reports += "down"
            }
        }
        val error = (transport(connectivity = connectivity).execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.Offline>(error)
        assertTrue(wire.requests.isEmpty())
    }

    /** A platform without a network observer (desktop): a report is all it knows. */
    private class ReportedConnectivity : Connectivity {
        val reports = mutableListOf<String>()
        override val status = MutableStateFlow<NetworkStatus>(NetworkStatus.Unknown)

        override fun reportReachable() {
            reports += "up"
            status.value = NetworkStatus.Online()
        }

        override fun reportUnreachable() {
            reports += "down"
            status.value = NetworkStatus.Offline
        }
    }

    private fun dropped(reused: Boolean?) =
        WireOutcome.Failure(TransportFailure.ConnectionFailed("IOException"), true, FailureCause("IOException", "unexpected end of stream", reused))

    @Test
    fun aCallIsNotOfflineBecauseOfItsOwnFailedAttempt() = runTest {
        val connectivity = ReportedConnectivity()
        wire.enqueue { dropped(reused = true) }
        wire.enqueue { dropped(reused = null) }
        wire.enqueue(200, """{"id":"u1"}""")
        assertIs<StapelResult.Ok<Me>>(transport(connectivity = connectivity).execute(getMe, OperationCall()))
        assertEquals(3, wire.requests.size)
        assertEquals(listOf("up"), connectivity.reports)
    }

    /** A server that restarts must not get every client back at the same moment: only a closed kept connection is no news. */
    @Test
    fun onlyTheRepetitionAfterAClosedKeptConnectionDoesNotWaitAndOnlyOnce() = runTest {
        suspend fun waits(vararg reused: Boolean?): List<Boolean> {
            val sentAt = mutableListOf<Long>()
            wire.fallback = { dropped(reused[sentAt.size]).also { sentAt += testScheduler.currentTime } }
            transport().execute(getMe, OperationCall())
            return sentAt.zipWithNext { a, b -> b > a }
        }
        assertEquals(listOf(false, true), waits(true, true, true))
        assertEquals(listOf(true, true), waits(false, false, false))
        assertEquals(listOf(true, true), waits(null, null, null))
        assertEquals(listOf(true, true), waits(false, true, true))
    }

    @Test
    fun anUnreachedServerIsReportedOnceWhenTheCallGivesUp() = runTest {
        val connectivity = ReportedConnectivity()
        wire.fallback = { dropped(reused = false) }
        val error = (transport(connectivity = connectivity).execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.ConnectionFailed>(error)
        assertEquals(3, wire.requests.size)
        assertEquals(listOf("down"), connectivity.reports)
    }

    @OptIn(stapel.result.InternalStapelApi::class)
    @Test
    fun aCallerThatMayRepeatTheCallIsAskedBeforeTheDeviceIsCalledOffline() = runTest {
        val connectivity = ReportedConnectivity()
        wire.fallback = { dropped(reused = false) }
        val report = UnreachedReport()
        kotlinx.coroutines.withContext(report) { transport(connectivity = connectivity).execute(requestOtp, OperationCall(body = OtpRequest("+1"))) }
        assertEquals(emptyList(), connectivity.reports)
        repeat(2) { report.tell() }
        assertEquals(listOf("down"), connectivity.reports)
    }

    @Test
    fun aWriteLostOnAKeptConnectionIsNotRepeatedAndSaysNothingAboutTheNetwork() = runTest {
        val connectivity = ReportedConnectivity()
        val silent = WireOutcome.Failure(TransportFailure.Timeout(TimeoutPhase.Socket, "socket timeout"), true, FailureCause("SocketTimeoutException", "timeout", true))
        for ((n, lost) in listOf(dropped(reused = true), silent).withIndex()) {
            wire.fallback = { lost }
            val error = (transport(connectivity = connectivity).execute(requestOtp, OperationCall(body = OtpRequest("+1"))) as StapelResult.Err).error.failure()
            assertEquals(lost.error, error)
            assertEquals(n + 1, wire.requests.size)
            assertTrue(connectivity.reports.isEmpty(), "$lost: ${connectivity.reports}")
        }
    }

    @Test
    fun aFailedAttemptIsLoggedWithItsCauseByTheOperationsName() = runTest {
        for (level in listOf(LogLevel.Info, LogLevel.Warn)) {
            val lines = LinesOf(level)
            wire.fallback = { dropped(reused = true) }
            StapelTransport(deps(logger = lines), transport = wire, authenticator = FakeAuthenticator(token = "t0ken"))
                .execute(getMe, OperationCall(query = listOf("phone" to "12025550100")))
            val expected = "failed, the request may have arrived, ${if (level == LogLevel.Info) "trying again" else "giving up"}: " +
                "IOException: unexpected end of stream (kept connection)"
            val numbers = if (level == LogLevel.Info) listOf(1, 2) else listOf(3)
            assertEquals(numbers.map { "auth_me: attempt $it $expected" }, lines.lines.toList())
        }
    }

    @Test
    fun anAttemptAPluginRecoversOrFailsIsLoggedToo() = runTest {
        for (recovery in listOf(Recovery.Retry(), Recovery.Fail(TransportFailure.Unexpected("no")))) {
            val lines = LinesOf(if (recovery is Recovery.Retry) LogLevel.Info else LogLevel.Warn)
            val plugin = object : NetworkPlugin {
                override val id = "test.recover"
                override suspend fun recover(context: RequestContext, error: stapel.result.StapelError) = recovery
            }
            wire.enqueue { dropped(reused = false) }
            wire.enqueue(200, """{"id":"u1"}""")
            StapelTransport(deps(logger = lines), transport = wire, authenticator = FakeAuthenticator(token = "t0ken"), plugins = listOf(plugin))
                .execute(getMe, OperationCall())
            assertEquals(1, lines.lines.size, "$recovery: ${lines.lines}")
        }
    }

    @Test
    fun aDeviceKnownToHaveNoNetworkIsNotAskedAgain() = runTest {
        val connectivity = ReportedConnectivity()
        wire.fallback = { WireOutcome.Failure(TransportFailure.Offline("no network address"), false) }
        val error = (transport(connectivity = connectivity).execute(getMe, OperationCall()) as StapelResult.Err).error.failure()
        assertIs<TransportFailure.Offline>(error)
        assertEquals(1, wire.requests.size)
        assertEquals(listOf("down"), connectivity.reports)
    }

    @Test
    fun aLoggedMessageHasNoUrlPastTheHost() {
        assertEquals(
            "timed out [url=https://api.example.com request_timeout=5 ms] at http://127.0.0.1:80",
            loggableText("timed out [url=https://user:pw@api.example.com/me/?token=a,b;c, request_timeout=5 ms]\nat http://127.0.0.1:80/x#frag"),
        )
        assertEquals("unexpected end of stream on https://api.example.com", loggableText("unexpected end of stream on https://api.example.com/..."))
        assertEquals(null, causeOf(IllegalArgumentException("header 'Bearer t0ken' contains an illegal character")).message, "only an I/O fault is quoted")
        assertEquals("reset", causeOf(kotlinx.io.IOException("reset")).message)
    }

    // URL ------------------------------------------------------------------------------------

    @Test
    fun pathParamsAreEncodedAndNullQueryValuesDropped() = runTest {
        val session = spec<Unit, Unit>(id = "s", method = "DELETE", path = "/auth/api/v1/sessions/{id}/", responseKind = stapel.wire.ResponseKind.Empty, success = mapOf(204 to null))
        val t = StapelTransport(deps(testEnvironment("https://h.example.com/identity/v2")), transport = wire)
        assertEquals(
            "https://h.example.com/identity/v2/sessions/a%2Fb%20c/?f.brand=x&f.brand=y",
            t.url(session, OperationCall<Unit>(pathParams = listOf("a/b c"), query = listOf("f.brand" to "x", "skip" to null, "f.brand" to "y"))),
        )
    }

    @Test
    fun acceptLanguageCarriesTheBaseLanguage() {
        assertEquals("ru-RU,ru;q=0.9", acceptLanguage("ru-RU"))
        assertEquals("en", acceptLanguage("en"))
    }
}
