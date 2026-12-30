@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, stapel.result.InternalStapelApi::class)

package stapel.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.runtime.LogLevel
import stapel.runtime.NetworkStatus
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.testing.FakeConnectivity
import stapel.testing.FakeTransport
import stapel.wire.AuthRequirement
import stapel.wire.BodyEncoding
import stapel.wire.CallAccount
import stapel.wire.DeferredWrite
import stapel.wire.OperationCall
import stapel.wire.OperationKind
import stapel.wire.OperationSpec
import stapel.wire.ResponseKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Whose request a call is: settled when it is made, named to the server, never changed on the way. */
class CallIdentityTest {
    private object FixedClock : kotlin.time.Clock {
        override fun now(): kotlin.time.Instant = kotlin.time.Instant.fromEpochSeconds(1_800_000_000)
    }

    private val wire = FakeTransport()

    /** A session that can become another account's at any moment; [cookies]: its credential travels by itself. */
    private class Session(var account: String?, private val cookies: Boolean = true) : RequestAuthenticator {
        var session = 1L
        var gate: CompletableDeferred<Unit>? = null
        var question: CompletableDeferred<Unit>? = null
        val mismatches = mutableListOf<String?>()
        var signedOut = false

        fun become(other: String) {
            account = other
            session++
        }

        override suspend fun accessToken(): String? = null

        override suspend fun credential(): SessionCredential? {
            gate?.await()
            return when {
                signedOut -> null
                cookies -> SessionCredential.Cookies(1, session, account)
                else -> SessionCredential.Bearer("T-$account", session, account)
            }
        }

        override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Refreshed("x")

        override fun caller(): SessionCaller? = if (cookies && !signedOut) SessionCaller(session, account) else null

        override suspend fun settleIdentity() {
            question?.await()
        }

        /** What the question after a refusal finds. */
        var found: String? = "b"

        override suspend fun recheckIdentity(refused: SessionCredential): IdentityVerdict {
            mismatches += refused.accountId
            found?.takeIf { it != account }?.let(::become)
            return when (found) {
                null -> IdentityVerdict.Unknown
                refused.accountId -> IdentityVerdict.Same
                else -> IdentityVerdict.Changed
            }
        }
    }

    private class Kept(override val accountId: String?) : DeferredWrite {
        override val workspaceId: String? = null
    }

    private fun transport(
        session: RequestAuthenticator,
        config: NetworkConfig = NetworkConfig(expectedAccount = ExpectedAccount(services = mapOf("auth" to true, "chat" to true))),
        services: ExpectedAccountServices? = null,
    ) = StapelTransport(deps(), config, session, null, emptyList(), wire, services)

    /** The switch as the app has it, outside a browser unless [page] says otherwise. */
    private fun TestScope.services(
        config: ExpectedAccount?,
        page: String? = null,
        logger: StapelLogger = NoopLogger,
        support: ExpectedAccountSupport = ServiceVersions(wire),
    ) = ExpectedAccountServices(config, deps().environment, support, backgroundScope, FixedClock, logger, page)

    private fun write(auth: AuthRequirement = AuthRequirement.Required): OperationSpec<Unit, Me, TestError> =
        spec(id = "write", method = "POST", auth = auth, success = mapOf(200 to Me.serializer()))

    private fun ok() = wire.enqueue(200, """{"id":"u1"}""")

    private fun StapelResult<*, TestError>.failure(): TransportFailure = ((this as StapelResult.Err).error as TestError.Transport).failure

    private fun lastExpected(): String? = wire.requests.last().header(ExpectedAccount.DEFAULT_HEADER)

    @Test
    fun aSwitchWhileTheCredentialIsWaitedForSendsNothing() = runTest {
        for (auth in listOf(AuthRequirement.Required, AuthRequirement.Optional)) {
            val session = Session("a").apply { gate = CompletableDeferred() }
            val call = async { transport(session).execute(write(auth), OperationCall()) }
            runCurrent()
            session.become("b")
            session.gate?.complete(Unit)
            assertNull(assertIs<TransportFailure.Unauthenticated>(call.await().failure()).envelope)
            assertTrue(wire.requests.isEmpty(), "a's write was sent under b's session")
        }
    }

    /** Begun before the start had read who is signed in, and signed out before it could be sent. */
    @Test
    fun aWriteBegunBeforeItsSessionWasKnownEndsWithIt() = runTest {
        val inner = Session("a").apply { signedOut = true }
        val session = object : RequestAuthenticator by inner {
            override suspend fun callerWhenReady(): SessionCaller? {
                inner.signedOut = false
                return inner.caller()
            }

            override suspend fun credential(): SessionCredential? = null.also { inner.signedOut = true }
        }
        assertIs<TransportFailure.Unauthenticated>(transport(session).execute(write(AuthRequirement.Optional), OperationCall()).failure())
        assertTrue(wire.requests.isEmpty())
    }

    /** What is made as an account is never sent as nobody's, whatever a visitor may do. */
    @Test
    fun aCallMadeAsAnAccountEndsWithItsSessionAlsoWhenOpenToVisitors() = runTest {
        for (cookies in listOf(true, false)) {
            val session = Session("a", cookies).apply { gate = CompletableDeferred() }
            val op = spec<Unit, Me>(auth = AuthRequirement.Optional, success = mapOf(200 to Me.serializer()))
            val call = async { withContext(CallAccount("a")) { transport(object : RequestAuthenticator by session {
                override suspend fun callerWhenReady(): SessionCaller = SessionCaller(session.session, session.account)
            }).execute(op, OperationCall()) } }
            runCurrent()
            session.signedOut = true
            session.gate?.complete(Unit)
            assertIs<TransportFailure.Unauthenticated>(call.await().failure(), "cookies=$cookies")
            assertTrue(wire.requests.isEmpty(), "cookies=$cookies")
        }
    }

    @Test
    fun aSignOutMeanwhileLeavesAnOptionalReadAnonymousAndSendsNoWrite() = runTest {
        for (query in listOf(true, false)) {
            val session = Session("a").apply { gate = CompletableDeferred() }
            val op = if (query) spec<Unit, Me>(auth = AuthRequirement.Optional, success = mapOf(200 to Me.serializer())) else write(AuthRequirement.Optional)
            if (query) ok()
            val before = wire.requests.size
            val call = async { transport(session).execute(op, OperationCall()) }
            runCurrent()
            session.signedOut = true
            session.gate?.complete(Unit)
            assertEquals(query, call.await() is StapelResult.Ok)
            assertEquals(if (query) 1 else 0, wire.requests.size - before)
        }
    }

    @Test
    fun aDeferredWriteIsSentOnlyUnderItsMakersSession() = runTest {
        for (cookies in listOf(true, false)) {
            val session = Session("b", cookies)
            val t = transport(session)
            val before = wire.requests.size
            val held = Kept("a").deliver { t.execute(write(), OperationCall()) }
            assertIs<Delivery.Held<TestError>>(held)
            assertEquals(before, wire.requests.size, "a's write was sent as b")
            // An optional operation too: it is a's, not anonymous.
            assertIs<Delivery.Held<TestError>>(Kept("a").deliver { t.execute(write(AuthRequirement.Optional), OperationCall()) })
            session.signedOut = true
            assertIs<Delivery.Held<TestError>>(Kept("a").deliver { t.execute(write(AuthRequirement.Optional), OperationCall()) })
            assertEquals(before, wire.requests.size)
            session.signedOut = false
            session.become("a")
            ok()
            assertIs<Delivery.Settled<Me, TestError>>(Kept("a").deliver { t.execute(write(), OperationCall()) })
            assertEquals("a", lastExpected())
        }
    }

    @Test
    fun aDeferredWriteOfAnUnnamedSessionNeedsAnUnnamedSession() = runTest {
        val session = Session(null)
        ok()
        assertIs<Delivery.Settled<Me, TestError>>(Kept(null).deliver { transport(session).execute(write(), OperationCall()) })
        assertNull(lastExpected())
        session.account = "b"
        assertIs<Delivery.Held<TestError>>(Kept(null).deliver { transport(session).execute(write(), OperationCall()) })
        assertEquals(1, wire.requests.size)
    }

    @Test
    fun aDeferredWriteWaitsForAnOpenQuestionAboutTheIdentity() = runTest {
        val session = Session("a").apply { question = CompletableDeferred() }
        val sending = async { Kept("a").deliver { transport(session).execute(write(), OperationCall()) } }
        runCurrent()
        assertTrue(wire.requests.isEmpty())
        session.become("b")
        session.question?.complete(Unit)
        assertIs<Delivery.Held<TestError>>(sending.await())
        assertTrue(wire.requests.isEmpty())
    }

    @Test
    fun aRefusalThatIsNotAboutTheSessionIsSettled() = runTest {
        wire.enqueueEnvelope(400, "error.400.test", error = "no", language = "en")
        val settled = Kept("a").deliver { transport(Session("a")).execute(write(), OperationCall()) }
        assertIs<StapelResult.Err<TestError>>(assertIs<Delivery.Settled<Me, TestError>>(settled).result)
    }

    // --- a question on the bare transport -----------------------------------------------------------

    /** The app's own "whose cookies are these" inside a delivery: not sent, and not mistaken for a session that is gone. */
    @Test
    fun aBareCallInsideADeliveryIsAnErrorThatSaysSo() = runTest {
        for (status in listOf(NetworkStatus.Online(), NetworkStatus.Offline)) {
            for (auth in listOf(AuthRequirement.Optional, AuthRequirement.Required)) {
                val log = LinesOf(LogLevel.Error)
                val bare = StapelTransport(deps(connectivity = FakeConnectivity(status), logger = log), transport = wire)
                val question = spec<Unit, Me>(id = "whose", auth = auth, success = mapOf(200 to Me.serializer()))
                val delivery = Kept("a").deliver { bare.execute(question, OperationCall()) }
                val failure = assertIs<Delivery.Settled<Me, TestError>>(delivery, "$auth, $status: the write is held").result.failure()
                val detail = assertIs<TransportFailure.Unexpected>(failure).detail
                assertTrue("whose" in detail && "CallAccount" in detail && "recheck" in detail, detail)
                assertEquals(listOf(detail), log.lines)
                assertTrue(wire.requests.isEmpty(), "a's call was sent as whoever the cookies belong to")
            }
        }
    }

    @Test
    fun aBareCallThatIsNobodysIsSentAsBefore() = runTest {
        val bare = StapelTransport(deps(), transport = wire)
        repeat(2) { ok() }
        val open = spec<Unit, Me>(auth = AuthRequirement.None, success = mapOf(200 to Me.serializer()))
        assertIs<StapelResult.Ok<Me>>(withContext(CallAccount("a")) { bare.execute(open, OperationCall()) })
        assertIs<StapelResult.Ok<Me>>(bare.execute(spec<Unit, Me>(auth = AuthRequirement.Optional, success = mapOf(200 to Me.serializer())), OperationCall()))
        assertIs<TransportFailure.Unauthenticated>(bare.execute(getMe, OperationCall()).failure())
        assertEquals(2, wire.requests.size)
    }

    // --- the header ------------------------------------------------------------------------------

    @Test
    fun writesNameTheAccountAndSoDoReadsThatTravelWithCookies() = runTest {
        for (cookies in listOf(true, false)) {
            val t = transport(Session("a", cookies))
            repeat(3) { ok() }
            t.execute(write(), OperationCall())
            assertEquals("a", lastExpected())
            val read = if (cookies) "a" else null
            t.execute(getMe, OperationCall())
            assertEquals(read, lastExpected())
            withContext(CallAccount("a")) { t.execute(getMe, OperationCall()) }
            assertEquals(read, lastExpected(), "a bearer's read names nobody, whoever's it is")
            for (method in listOf("GET", "POST")) {
                ok()
                val open = OperationSpec<Unit, Me, TestError>(
                    id = "open", module = "chat", method = method, path = "/chat/api/v1/open/",
                    kind = if (method == "GET") OperationKind.Query else OperationKind.Mutation, auth = AuthRequirement.Optional,
                    bodyEncoding = BodyEncoding.None, body = null, responseKind = ResponseKind.Json, success = mapOf(200 to Me.serializer()), errors = getMe.errors,
                )
                t.execute(open, OperationCall())
                assertEquals(read, lastExpected(), "open to a visitor, and made by somebody: $method")
            }
            ok()
            t.execute(write(AuthRequirement.Optional), OperationCall())
            assertNull(lastExpected(), "a sign-in or a refresh would name the account it is about to change")
            ok()
            withContext(CallAccount("a")) { t.execute(write(AuthRequirement.Optional), OperationCall()) }
            assertEquals("a", lastExpected(), "a deferred write always names its account")
        }
    }

    /** The sign-out of a session that has ended here goes over the bare transport, and still says whose cookies it means. */
    @Test
    fun aBareCallAboutTheCookiesOfAnAccountNamesIt() = runTest {
        val here = deps().environment.endpoint("auth").origin
        val rule = ExpectedAccount()
        val cases = listOf(
            Triple("the page's own origin", services(rule, page = here, support = { _, _ -> true }), "a"),
            Triple("another origin", services(rule, page = "https://app.elsewhere.test"), null),
            Triple("off", services(null, page = here), null),
        )
        for ((case, services, expected) in cases) {
            val bare = StapelTransport(deps(), NetworkConfig(expectedAccount = rule.takeIf { case != "off" }), transport = wire, expectedAccount = services)
            repeat(3) { ok() }
            val signOut = write(AuthRequirement.Optional)
            assertIs<StapelResult.Ok<Me>>(withContext(CookieOwner("a")) { bare.execute(signOut, OperationCall()) }, case)
            assertEquals(expected, lastExpected(), case)
            bare.execute(signOut, OperationCall())
            assertNull(lastExpected(), "$case: nobody was named")
            withContext(CookieOwner(" ")) { bare.execute(signOut, OperationCall()) }
            assertNull(lastExpected(), "$case: blank")
        }
    }

    @Test
    fun aMismatchOfABareCallIsSaidAndNotRepeated() = runTest {
        val bare = StapelTransport(deps(), NetworkConfig(expectedAccount = ExpectedAccount(services = mapOf("auth" to true))), transport = wire)
        wire.enqueueEnvelope(409, ExpectedAccount.DEFAULT_MISMATCH_CODE, error = "no", language = "en")
        val failure = withContext(CookieOwner("a")) { bare.execute(write(AuthRequirement.Optional), OperationCall()) }.failure()
        assertEquals(409, assertIs<TransportFailure.Unauthenticated>(failure).status)
        assertEquals(1, wire.requests.size)
    }

    @Test
    fun aCallCannotNameTheAccountItself() = runTest {
        ok()
        transport(Session("a")).execute(write(), OperationCall(headers = listOf("x-stapel-expected-account" to "b")))
        assertEquals("a", lastExpected())
        ok()
        transport(Session("a", cookies = false)).execute(getMe, OperationCall(headers = listOf("x-stapel-expected-account" to "b")))
        assertNull(lastExpected())
        assertTrue(isCredentialHeader(ExpectedAccount.DEFAULT_HEADER), "it never leaves the credential origins")
    }

    private fun byCall(): OperationCall<Unit> = OperationCall(headers = listOf("x-stapel-expected-account" to "secret-id"))

    private val byPlugin = object : NetworkPlugin {
        override val id: String = "host"
        override val order: Int = 1

        override suspend fun decorate(context: RequestContext) = context.setHeader(ExpectedAccount.DEFAULT_HEADER, "secret-id")
    }

    /** However the host sets it, on whatever call: it is taken off as before, and that is said once and shown. */
    @Test
    fun aHeaderOfTheHostsOwnIsTakenOffAndSaidSo() = runTest {
        for (plugin in listOf(false, true)) {
            for ((op, named) in listOf(getMe to "a", write() to "a", write(AuthRequirement.Optional) to null, write(AuthRequirement.None) to null)) {
                val log = LinesOf(LogLevel.Warn)
                val config = ExpectedAccount(services = mapOf("auth" to true))
                val switch = services(config, logger = log)
                val t = StapelTransport(
                    deps(), NetworkConfig(expectedAccount = config), Session("a"), null, if (plugin) listOf(byPlugin) else emptyList(), wire, switch,
                )
                repeat(3) {
                    ok()
                    t.execute(op, if (plugin) OperationCall() else byCall())
                    assertEquals(named, lastExpected(), "what is sent does not change")
                }
                assertEquals(mapOf("auth" to ExpectedAccountState.HostHeaderRemoved), switch.states.value, "${op.id} ${op.auth}, plug-in: $plugin")
                val line = log.lines.single()
                assertTrue("'auth'" in line && ExpectedAccount.DEFAULT_HEADER in line && "secret-id" !in line, line)
            }
        }
    }

    @Test
    fun aHeaderThatStaysOnIsNotReported() = runTest {
        val log = LinesOf(LogLevel.Warn)
        val switch = services(null, logger = log)
        ok()
        transport(Session("a"), NetworkConfig(expectedAccount = null), switch).execute(write(), byCall())
        assertEquals("secret-id", lastExpected(), "with the check off the header is the app's own")
        assertTrue(switch.states.value.isEmpty() && log.lines.isEmpty())
    }

    @Test
    fun aCallWithoutACredentialNamesNobody() = runTest {
        ok()
        transport(Session("a")).execute(write(AuthRequirement.None), OperationCall())
        assertNull(lastExpected())
    }

    @Test
    fun theNamesAreConfigurationAndTheHeaderCanBeLeftOut() = runTest {
        ok()
        transport(Session("a"), NetworkConfig(expectedAccount = ExpectedAccount("X-Who", "error.409.who", services = mapOf("auth" to true)))).execute(write(), OperationCall())
        assertEquals("a", wire.requests.last().header("X-Who"))
        assertNull(lastExpected())
        ok()
        transport(Session("a"), NetworkConfig(expectedAccount = null)).execute(write(), OperationCall())
        assertNull(lastExpected())
    }

    @Test
    fun aWriteRepeatedAfterA401NamesTheSameAccount() = runTest {
        wire.enqueueEnvelope(401, "error.401.test", error = "no", language = "en")
        ok()
        assertIs<StapelResult.Ok<Me>>(transport(Session("AB-1", cookies = false)).execute(write(), OperationCall()))
        assertEquals(listOf<String?>("AB-1", "AB-1"), wire.requests.map { it.header(ExpectedAccount.DEFAULT_HEADER) })
    }

    // --- which services get it ----------------------------------------------------------------------

    @Test
    fun aServiceGetsTheHeaderWhenItSaysItChecksIt() = runTest {
        val body = mapOf("""{"capabilities":{"expected_account":true}}""" to "a", """{"capabilities":{"expected_account":false}}""" to null, "{}" to null)
        for ((answer, named) in body) {
            val before = wire.requests.size
            val t = transport(Session("a"), NetworkConfig(), services(ExpectedAccount()))
            val asked = wire.versionRequests.size
            wire.version = { WireOutcome.Response(200, emptyList(), answer.encodeToByteArray()) }
            repeat(3) { ok() }
            t.execute(getMe, OperationCall())
            repeat(2) { t.execute(write(), OperationCall()) }
            val sent = wire.requests.drop(before)
            val questions = wire.versionRequests.drop(asked)
            assertEquals(1, questions.size, "asked once")
            assertNull(questions.single().header(ExpectedAccount.DEFAULT_HEADER))
            assertEquals(listOf(named, named), sent.filter { it.method == "POST" }.map { it.header(ExpectedAccount.DEFAULT_HEADER) }, answer)
        }
    }

    @Test
    fun aServiceThatDoesNotSayIsUpToTheConfiguration() = runTest {
        for ((config, named) in listOf(
            ExpectedAccount() to null,
            ExpectedAccount(whenUnknown = true) to "a",
        )) {
            val before = wire.versionRequests.size
            repeat(2) { ok() }
            val t = transport(Session("a"), NetworkConfig(expectedAccount = config), services(config))
            repeat(2) { t.execute(write(), OperationCall()) }
            runCurrent()
            assertEquals(1, wire.versionRequests.size - before, "not asked again at once")
            assertEquals(named, lastExpected())
        }
        for ((on, named) in listOf(true to "a", false to null)) {
            val before = wire.versionRequests.size
            ok()
            val config = ExpectedAccount(services = mapOf(write().module to on), whenUnknown = !on)
            transport(Session("a"), NetworkConfig(expectedAccount = config), services(config)).execute(write(), OperationCall())
            assertEquals(0, wire.versionRequests.size - before, "a service the host decided for is not asked")
            assertEquals(named, lastExpected())
        }
    }

    @Test
    fun aSwitchWhileTheServiceIsAskedSendsNothing() = runTest {
        val session = Session("a")
        val asked = CompletableDeferred<Unit>()
        val t = transport(session, NetworkConfig(), services(ExpectedAccount()) { _, _ -> asked.await(); true })
        val call = async { t.execute(write(), OperationCall()) }
        runCurrent()
        session.become("b")
        asked.complete(Unit)
        assertIs<TransportFailure.Unauthenticated>(call.await().failure())
        assertTrue(wire.requests.isEmpty())
    }

    /** A web page and an API on another origin, or an API that did not say: a later write is not told, and nothing waited. */
    @Test
    fun aWriteThatWouldNotNameItsAccountAnywayWaitsForNoAnswer() = runTest {
        for ((page, config) in listOf(
            "https://elsewhere.test" to ExpectedAccount(),
            null to ExpectedAccount(services = mapOf("auth" to false)),
            null to null,
        )) {
            ok()
            var asked = 0
            val config2 = NetworkConfig(expectedAccount = config)
            val t = transport(Session("a"), config2, services(config, page) { _, _ -> asked++; awaitCancellation() })
            val before = testScheduler.currentTime
            assertIs<StapelResult.Ok<Me>>(t.execute(write(), OperationCall()))
            assertEquals(before, testScheduler.currentTime)
            assertEquals(0, asked)
            assertNull(lastExpected())
        }
    }

    @Test
    fun aVersionAddressThatHangsCostsACookieSessionsFirstWriteASecondAndABearersNothing() = runTest {
        for (cookies in listOf(true, false)) {
            repeat(2) { ok() }
            val t = transport(Session("a", cookies), NetworkConfig(), services(ExpectedAccount()) { _, _ -> awaitCancellation() })
            ok()
            val before = testScheduler.currentTime
            t.execute(getMe, OperationCall())
            assertEquals(before, testScheduler.currentTime, "a read never waits for it")
            t.execute(write(), OperationCall())
            assertEquals(if (cookies) 1_000 else 0, testScheduler.currentTime - before)
            t.execute(write(), OperationCall())
            assertNull(lastExpected())
        }
    }

    @Test
    fun theVersionAddressIsTheServicesOwn() {
        val monolith = { _: String, path: String -> "https://host.test$path" }
        assertEquals("https://host.test/chat/api/version/", versionUrl("chat", "/chat/api/v1/conversations/{id}", monolith))
        assertNull(versionUrl("chat", "conversations/", monolith))
        assertNull(versionUrl("chat", "/chat/api/v1/x") { _, _ -> "https://gw.test/talk/x" }, "a base URL of its own stands in for the mount")
    }

    // --- the refusal ------------------------------------------------------------------------------

    @Test
    fun aMismatchAsksTheSessionAndIsNeverRepeated() = runTest {
        val session = Session("a")
        wire.enqueueEnvelope(409, ExpectedAccount.DEFAULT_MISMATCH_CODE, error = "no", language = "en")
        val refused = Kept("a").deliver { transport(session).execute(write(), OperationCall()) }
        val failure = assertIs<TransportFailure.Unauthenticated>((assertIs<Delivery.Held<TestError>>(refused).error as TestError.Transport).failure)
        assertEquals(409, failure.status)
        assertEquals(listOf<String?>("a"), session.mismatches)
        assertEquals(1, wire.requests.size, "repeated as the other account")
    }

    @Test
    fun aMismatchAnsweredWithTheSameAccountIsRepeatedOnce() = runTest {
        val session = Session("a").apply { found = "a" }
        wire.enqueueEnvelope(409, ExpectedAccount.DEFAULT_MISMATCH_CODE, error = "no", language = "en")
        ok()
        assertIs<StapelResult.Ok<Me>>(transport(session).execute(write(), OperationCall()))
        assertEquals(listOf<String?>("a", "a"), wire.requests.map { it.header(ExpectedAccount.DEFAULT_HEADER) })
        repeat(2) { wire.enqueueEnvelope(409, ExpectedAccount.DEFAULT_MISMATCH_CODE, error = "no", language = "en") }
        assertIs<Delivery.Held<TestError>>(Kept("a").deliver { transport(session).execute(write(), OperationCall()) })
        assertEquals(4, wire.requests.size, "once, not for ever")
    }

    @Test
    fun aMismatchNobodyCanExplainIsNotRepeated() = runTest {
        val session = Session("a").apply { found = null }
        wire.enqueueEnvelope(409, ExpectedAccount.DEFAULT_MISMATCH_CODE, error = "no", language = "en")
        assertIs<Delivery.Held<TestError>>(Kept("a").deliver { transport(session).execute(write(), OperationCall()) })
        assertEquals(1, wire.requests.size)
    }

    @Test
    fun aMalformedIdIsTheOperationsOwnRefusal() = runTest {
        val session = Session("a")
        wire.enqueueEnvelope(400, ExpectedAccount.INVALID_CODE, error = "no", language = "en")
        assertIs<Delivery.Settled<Me, TestError>>(Kept("a").deliver { transport(session).execute(write(), OperationCall()) })
        assertTrue(session.mismatches.isEmpty())
    }

    @Test
    fun idsAreComparedWithoutRegardToCaseAndSentAsGiven() = runTest {
        ok()
        assertIs<Delivery.Settled<Me, TestError>>(Kept("AB-1").deliver { transport(Session("ab-1")).execute(write(), OperationCall()) })
        assertEquals("ab-1", lastExpected())
    }

    @Test
    fun anotherConflictIsTheOperationsOwn() = runTest {
        val session = Session("a")
        wire.enqueueEnvelope(409, "error.409.test", error = "no", language = "en")
        val result = transport(session).execute(write(), OperationCall())
        assertFalse((result as StapelResult.Err).error.let { it is TestError.Transport && it.failure is TransportFailure.Unauthenticated })
        assertTrue(session.mismatches.isEmpty())
    }
}
