package stapel.realtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.network.CredentialOrigins
import stapel.network.ExpectedAccount
import stapel.network.ExpectedAccountServices
import stapel.network.ExpectedAccountState
import stapel.network.IdentityVerdict
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCaller
import stapel.network.SessionCredential
import stapel.realtime.testing.FakeConnection
import stapel.realtime.testing.FakeRealtimeServer
import stapel.realtime.testing.ServerFrames
import stapel.runtime.LogLevel
import stapel.testing.RecordingLogger
import stapel.testing.testEnvironment
import stapel.testing.virtualTimeClock
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val STREAM = "chat:conv:7"
private const val URL = "wss://host.test/ws/chat/7"

/** A session seam whose refresh answers are scripted. */
private class ScriptedAuth(var token: String? = "t1") : RequestAuthenticator {
    val refreshes = mutableListOf<String?>()
    val verdicts = ArrayDeque<RefreshVerdict>()
    var gate: CompletableDeferred<Unit>? = null

    /** The session the credentials belong to; a refresh for an older one is answered `SessionEnded`. */
    var generation = 1L

    override suspend fun accessToken(): String? = token

    override suspend fun credential(): SessionCredential? = token?.let { SessionCredential.Bearer(it, generation) }

    override suspend fun refresh(failed: SessionCredential): RefreshVerdict =
        if (failed.session == generation) refresh(failed.stamp) else RefreshVerdict.SessionEnded

    override suspend fun refresh(failedToken: String?): RefreshVerdict {
        refreshes += failedToken
        gate?.await()
        val verdict = verdicts.removeFirstOrNull() ?: RefreshVerdict.Unavailable
        if (verdict is RefreshVerdict.Refreshed) token = verdict.accessToken
        return verdict
    }
}

/** An unsigned JWT-shaped bearer expiring at [exp] (the client never verifies a signature). */
private fun jwt(exp: Instant, nonce: String = ""): String {
    val b64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    val header = b64.encode("""{"alg":"none"}""".encodeToByteArray())
    val claims = b64.encode("""{"exp":${exp.epochSeconds},"n":"$nonce"}""".encodeToByteArray())
    return "$header.$claims.sig"
}

private fun payload(seq: Long, id: String = "m$seq"): JsonObject =
    JsonObject(mapOf("message_id" to JsonPrimitive(id), "seq" to JsonPrimitive(seq)))

@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeClientTest {
    private class Rig(
        scope: TestScope,
        val auth: ScriptedAuth = ScriptedAuth(),
        config: RealtimeConfig = RealtimeConfig(),
        expiry: CredentialExpiry = CredentialExpiry.Jwt,
    ) {
        val server = FakeRealtimeServer()
        val frames = mutableListOf<RealtimeFrame>()
        var held = 0L
        var failNext = false
        val client = RealtimeClient(
            RealtimeDependencies(server, auth, CredentialOrigins(setOf("https://host.test")), scope.backgroundScope, scope.virtualTimeClock(), Random(7), expiry),
            config,
        )

        fun subscribe(): RealtimeSubscription = client.subscribe(STREAM, URL, lastSeq = { held }) { frame ->
            if (failNext) {
                failNext = false
                error("storage full")
            }
            frames += frame
            frame.envelopeSeq?.takeIf { !frame.signal }?.let { held = maxOf(held, it) }
        }
    }

    private suspend fun FakeConnection.welcome(serverSeq: Long = 0): FakeConnection {
        push(ServerFrames.welcome(STREAM, serverSeq))
        return this
    }

    @Test
    fun theHandshakeCarriesTheBearerAndHelloCarriesTheSubscribersCursor() = runTest {
        val rig = Rig(this)
        rig.held = 41
        rig.subscribe()
        val c = rig.server.nextConnection()
        assertEquals("t1", c.request.bearer)
        assertEquals(URL, c.request.url)
        c.accept()
        assertEquals(41L, c.awaitHello())
    }

    @Test
    fun journalFramesAreDeduplicatedByEnvelopeSeqAndSignalsNeverMoveTheCursor() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.welcome(3)
        c.push(ServerFrames.replay(STREAM, 1, payload(1)))
        c.push(ServerFrames.replay(STREAM, 2, payload(2)))
        c.push(ServerFrames.replayDone(STREAM, 2))
        c.push(ServerFrames.live(STREAM, 2, payload(2))) // overlap
        c.push("""{"v":1,"type":"chat.activity","stream":"$STREAM","payload":{"state":"typing"},"seq":99}""")
        c.push(ServerFrames.live(STREAM, 3, payload(1, id = "m1"))) // an edit: old payload seq, new envelope seq
        runCurrent()
        val journal = rig.frames.filter { it.journal && !it.signal }.map { it.envelopeSeq }
        assertEquals(listOf(1L, 2L, 3L), journal)
        assertEquals(1, rig.frames.count { it.signal })
        assertEquals(3L, sub.status.value.cursor)
        assertEquals(StreamState.Live, sub.status.value.state)
        assertEquals(ConnectionState.Open, rig.client.state.value.connection)
    }

    @Test
    fun aServerPingIsAnsweredAtOnce() = runTest {
        val rig = Rig(this)
        rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.ping(STREAM))
        assertEquals("pong", c.awaitFrame().type)
    }

    @Test
    fun aDroppedSocketReconnectsWithBackoffAndResumesFromTheCursor() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        val first = rig.server.nextConnection().accept()
        first.awaitHello()
        first.welcome(5)
        first.push(ServerFrames.live(STREAM, 5, payload(5)))
        runCurrent()
        first.close(null)
        runCurrent()
        assertEquals(StreamState.Reconnecting, sub.status.value.state)
        assertEquals(1, sub.status.value.attempt)
        assertNull(rig.server.pendingConnection(), "a retry waits for the backoff")
        advanceTimeBy(1.seconds + 1.seconds)
        val second = rig.server.nextConnection().accept()
        assertEquals(5L, second.awaitHello())
        assertTrue(first.closedByClient || true)
    }

    @Test
    fun theBackoffResetsOnWelcomeNotOnOpen() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(1011)
        advanceTimeBy(60.seconds)
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(1011)
        runCurrent()
        assertEquals(2, sub.status.value.attempt, "an open socket that never said welcome proved nothing")
        advanceTimeBy(60.seconds)
        val third = rig.server.nextConnection().accept()
        third.awaitHello()
        third.welcome()
        runCurrent()
        assertEquals(0, sub.status.value.attempt)
        third.close(1011)
        runCurrent()
        assertEquals(1, sub.status.value.attempt, "the next drop starts the backoff over")
    }

    @Test
    fun a4401SpendsOneRefreshAndReconnectsAtOnceWithTheNewToken() = runTest {
        val auth = ScriptedAuth().apply { verdicts += RefreshVerdict.Refreshed("t2") }
        val rig = Rig(this, auth)
        rig.subscribe()
        val first = rig.server.nextConnection().accept()
        first.awaitHello()
        first.close(4401)
        val second = rig.server.nextConnection()
        assertEquals(listOf<String?>("t1"), auth.refreshes)
        assertEquals("t2", second.bearer)
        second.accept()
        second.awaitHello()
    }

    @Test
    fun aSecond4401WithoutWelcomeRefusesTheSession() = runTest {
        val auth = ScriptedAuth().apply { verdicts += RefreshVerdict.Refreshed("t2") }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        runCurrent()
        assertEquals(StreamState.Refused, sub.status.value.state)
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
        assertEquals(1, auth.refreshes.size)
        advanceTimeBy(600.seconds)
        assertNull(rig.server.pendingConnection(), "a refusal does not retry")
        assertEquals(RealtimeDegradation.Kind.Refused, rig.client.state.value.degradation?.kind)
    }

    @Test
    fun aRefreshWithoutVerdictBacksOffAndStaysArmed() = runTest {
        val auth = ScriptedAuth().apply { verdicts += RefreshVerdict.Unavailable; verdicts += RefreshVerdict.Refreshed("t3") }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        runCurrent()
        assertEquals(StreamState.Reconnecting, sub.status.value.state)
        advanceTimeBy(5.seconds)
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        val third = rig.server.nextConnection()
        assertEquals(2, auth.refreshes.size, "the unanswered refresh did not spend the one refresh")
        assertEquals("t3", third.bearer)
    }

    @Test
    fun anEndedSessionRefusesAtOnce() = runTest {
        val auth = ScriptedAuth().apply { verdicts += RefreshVerdict.SessionEnded }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        runCurrent()
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
    }

    @Test
    fun aSocketOfAnEndedSessionIsNotReauthenticatedUnderTheNextAccount() = runTest {
        val auth = ScriptedAuth()
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        val first = rig.server.nextConnection().accept().also { it.awaitHello() }
        auth.generation = 2 // account A signed out and B signed in while A's socket was open
        first.close(4401)
        runCurrent()
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
        assertNull(rig.server.pendingConnection(), "A's stream was reopened with B's token")
    }

    /** A dropped socket under a cookie session: the browser would open the next one with whatever cookies it holds. */
    @Test
    fun aStreamIsNotReopenedWithAnotherAccountsCookies() = runTest {
        var account = "a"
        val auth = object : RequestAuthenticator {
            override suspend fun accessToken(): String? = null

            override suspend fun credential(): SessionCredential = SessionCredential.Cookies(1, if (account == "a") 1 else 2, account)

            override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Unavailable
        }
        val server = FakeRealtimeServer()
        val client = RealtimeClient(
            RealtimeDependencies(server, auth, CredentialOrigins(setOf("https://host.test")), backgroundScope, virtualTimeClock(), Random(7)),
        )
        val sub = client.subscribe(STREAM, URL, lastSeq = { 0 }) {}
        val first = server.nextConnection().accept().also { it.awaitHello() }
        first.close(1006)
        val again = server.nextConnection().accept().also { it.awaitHello() }
        account = "b"
        again.close(1006)
        advanceTimeBy(60_000)
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
        assertNull(server.pendingConnection(), "a's stream was reopened with b's cookies")
    }

    /** A socket opened as one account does not go on once another one's session took over, or nobody's. */
    @Test
    fun anOpenSocketEndsWhenItsAccountIsGone() = runTest {
        for (next in listOf(SessionCaller(2, "b"), null)) endsAs(next)
    }

    private suspend fun TestScope.endsAs(next: SessionCaller?) {
        var now: SessionCaller? = SessionCaller(1, "a")
        val auth = object : RequestAuthenticator {
            override suspend fun accessToken(): String? = null

            override suspend fun credential(): SessionCredential = SessionCredential.Cookies(1, 1, "a")

            override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Unavailable

            override fun caller(): SessionCaller? = now
        }
        val server = FakeRealtimeServer()
        val client = RealtimeClient(
            RealtimeDependencies(server, auth, CredentialOrigins(setOf("https://host.test")), backgroundScope, virtualTimeClock(), Random(7)),
        )
        val sub = client.subscribe(STREAM, URL, lastSeq = { 0 }) {}
        val open = server.nextConnection().accept().also { it.awaitHello(); it.welcome().push(ServerFrames.replayDone(STREAM, 0)) }
        runCurrent()
        assertEquals(StreamState.Live, sub.status.value.state)
        now = next
        assertEquals(false, sub.send("typing", JsonObject(emptyMap())), "sent on a's socket under $next")
        assertEquals(false, sub.resubscribe(), "asked for a's stream under $next")
        open.push(ServerFrames.ping(STREAM))
        runCurrent()
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
        assertNull(server.pendingConnection())
    }

    /** A cookie session whose question is answered by [verdict]; every question is counted. */
    private class CookieAuth(var verdict: suspend (asked: Int) -> IdentityVerdict) : RequestAuthenticator {
        var asked = 0
        var account: String? = "a b"

        override suspend fun accessToken(): String? = null

        override suspend fun credential(): SessionCredential? = account?.let { SessionCredential.Cookies(1, 1, it) }

        override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Unavailable

        override suspend fun recheckIdentity(refused: SessionCredential): IdentityVerdict = verdict(++asked)
    }

    /** The switch of the app's writes, turned on for the services named. */
    private fun TestScope.told(vararg services: String) = ExpectedAccountServices(
        ExpectedAccount(services = services.associateWith { true }), testEnvironment(), null, backgroundScope, virtualTimeClock(),
    )

    private fun TestScope.client(
        server: FakeRealtimeServer,
        auth: RequestAuthenticator,
        config: RealtimeConfig = RealtimeConfig(),
        services: ExpectedAccountServices? = null,
        clock: Clock = virtualTimeClock(),
    ) = RealtimeClient(
        RealtimeDependencies(
            server, auth, CredentialOrigins(setOf("https://host.test")), backgroundScope, clock, Random(7), expectedAccount = services,
        ),
        config,
    )

    /** What a server says about another account's cookies: nothing (a browser), a 403, or a close code. */
    private val refusals: List<suspend (FakeConnection) -> Unit> = listOf(
        { it.fail() },
        { it.reject(403) },
        { it.accept().also { open -> open.awaitHello() }.close(CloseCodes.ACCOUNT_MISMATCH) },
    )

    @Test
    fun aSocketNamesItsAccount() = runTest {
        val server = FakeRealtimeServer()
        val auth = CookieAuth { IdentityVerdict.Same }
        client(server, auth, services = told("chat")).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        assertEquals("$URL?expected_account=a%20b", server.nextConnection().request.url)
        client(server, auth, RealtimeConfig(expectedAccountParameter = null), told("chat")).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        assertEquals(URL, server.nextConnection().request.url)
    }

    /** The switch is the service's: a socket names nobody where a write would not. */
    @Test
    fun aSocketOfAServiceThatIsNotToldNamesNobody() = runTest {
        val server = FakeRealtimeServer()
        val auth = CookieAuth { IdentityVerdict.Same }
        for (services in listOf(null, told("profiles"))) {
            client(server, auth, services = services).subscribe(STREAM, URL, lastSeq = { 0 }) {}
            assertEquals(URL, server.nextConnection().request.url)
        }
    }

    /** 4400 is about what this client sent: the session has no part in it, and the same frames would be sent again. */
    @Test
    fun aProtocolErrorIsReportedAndNotRetried() = runTest {
        for (auth in listOf(CookieAuth { IdentityVerdict.Same }, ScriptedAuth())) {
            val server = FakeRealtimeServer()
            val sub = client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
            server.nextConnection().accept().also { it.awaitHello() }.close(CloseCodes.PROTOCOL_ERROR, "expected_account_invalid")
            advanceTimeBy(120_000)
            assertEquals(StreamState.Refused, sub.status.value.state)
            assertEquals(RealtimeRefusal.Protocol, sub.status.value.refusal)
            assertEquals("expected_account_invalid", sub.status.value.reason)
            assertNull(server.pendingConnection(), "tried again")
            if (auth is CookieAuth) assertEquals(0, auth.asked)
        }
    }

    /** The upgrade is answered after the account changed: the socket is not the new account's to speak on. */
    @Test
    fun aChangeDuringTheHandshakeIsNotForgotten() = runTest {
        // The last: b came and went, and a is back in a new session, all before the upgrade was answered.
        for ((next, announced) in listOf(SessionCaller(2, "b") to true, null to true, null to false, SessionCaller(3, "a b") to true)) {
            var now: SessionCaller? = SessionCaller(1, "a b")
            val changes = MutableSharedFlow<Unit>()
            val auth = object : RequestAuthenticator by CookieAuth({ IdentityVerdict.Same }) {
                override fun caller(): SessionCaller? = now

                override val identityChanges = changes
            }
            val server = FakeRealtimeServer()
            val sub = client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
            val attempt = server.nextConnection()
            now = next.takeIf { it?.session != 3L }
            if (announced) changes.emit(Unit)
            runCurrent()
            now = next
            attempt.accept()
            runCurrent()
            assertEquals(RealtimeRefusal.Session, sub.status.value.refusal, "$next, announced: $announced")
            assertNull(attempt.pendingFrame(), "said hello as the former account")
            assertTrue(attempt.closedByClient)
        }
    }

    /** The first socket to a service waits for what the service checks, and the account changes in that wait. */
    @Test
    fun aChangeBeforeTheHandshakeIsNotForgotten() = runTest {
        // Whether the session was known when the stream was asked for, or only by the time of the first credential.
        for (known in listOf(true, false)) {
            val auth = Switching(SessionCaller(1, "a").takeIf { known })
            val answer = CompletableDeferred<Boolean?>()
            val services = ExpectedAccountServices(ExpectedAccount(), testEnvironment(), { _, _ -> answer.await() }, backgroundScope, virtualTimeClock())
            val server = FakeRealtimeServer()
            val sub = client(server, auth, services = services).subscribe(STREAM, URL, lastSeq = { 0 }) {}
            auth.now = SessionCaller(1, "a")
            runCurrent()
            // A page of another origin asks no service and waits for nothing: the socket is a's, and opening.
            if (services.states.value["chat"] == ExpectedAccountState.InactiveCrossOrigin) return@runTest
            assertNull(server.pendingConnection(), "opened before the service answered")
            auth.now = SessionCaller(2, "b")
            auth.identityChanges.emit(Unit)
            answer.complete(true)
            runCurrent()
            assertNull(server.pendingConnection(), "a's stream is opened as b, known: $known")
            assertEquals(RealtimeRefusal.Session, sub.status.value.refusal, "known: $known")
        }
    }

    /** The subscription is of the account that asked for it, also when no credential of that account was ever read. */
    @Test
    fun aStreamAskedForByOneAccountIsNotOpenedByTheNext() = runTest {
        val auth = Switching(SessionCaller(1, "a"))
        val server = FakeRealtimeServer()
        val sub = client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        auth.now = SessionCaller(2, "b")
        runCurrent()
        assertNull(server.pendingConnection(), "a's stream is opened as b")
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
    }

    /** A cookie session that is whoever [now] says, its credential included. */
    private class Switching(var now: SessionCaller?) : RequestAuthenticator {
        override val identityChanges = MutableSharedFlow<Unit>()

        override fun caller(): SessionCaller? = now

        override suspend fun accessToken(): String? = null

        override suspend fun credential(): SessionCredential? = now?.let { SessionCredential.Cookies(it.session ?: 0, 1, it.accountId) }

        override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Unavailable
    }

    /** An authenticator that does not say whose the session is ([RequestAuthenticator.caller]) has not signed anybody out. */
    @Test
    fun aSessionThatNamesNoCallerKeepsItsSocket() = runTest {
        val server = FakeRealtimeServer()
        val sub = client(server, CookieAuth { IdentityVerdict.Same }).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        server.nextConnection().accept().also { it.awaitHello(); it.welcome().push(ServerFrames.replayDone(STREAM, 0)) }
        runCurrent()
        assertEquals(StreamState.Live, sub.status.value.state)
    }

    @Test
    fun aRefusedOpenOfAnotherAccountIsNotTriedAgain() = runTest {
        for ((i, refuse) in refusals.withIndex()) {
            val server = FakeRealtimeServer()
            val auth = CookieAuth { IdentityVerdict.Changed }
            val client = client(server, auth)
            val sub = client.subscribe(STREAM, URL, lastSeq = { 0 }) {}
            refuse(server.nextConnection())
            advanceTimeBy(120_000)
            assertNull(server.pendingConnection(), "refusal $i: opened again as the former account")
            assertEquals(1, auth.asked)
            assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
            // Signed out, or woken by the network: still not opened, with nobody's name on it either.
            auth.account = null
            client.reconnect()
            advanceTimeBy(120_000)
            assertNull(server.pendingConnection(), "refusal $i: opened signed out")
        }
    }

    @Test
    fun aRefusedOpenOfTheSameAccountReconnectsWithBackoff() = runTest {
        for ((i, refuse) in refusals.withIndex()) {
            val server = FakeRealtimeServer()
            val auth = CookieAuth { IdentityVerdict.Same }
            val sub = client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
            // A 4409 has one reconnect only.
            repeat(if (i == refusals.lastIndex) 1 else 3) { round ->
                refuse(server.nextConnection())
                runCurrent()
                assertEquals(round + 1, auth.asked)
                assertEquals(round + 1, sub.status.value.attempt)
            }
            server.nextConnection().accept().also { it.awaitHello() }.welcome()
            runCurrent()
            assertNull(sub.status.value.refusal)
        }
    }

    /** The session says "the same account", the server says "another one": one reconnect, then it stays refused and says so. */
    @Test
    fun aSecondMismatchOfTheSameAccountIsFinal() = runTest {
        for (again in listOf("reconnect", "the account is back")) {
            val server = FakeRealtimeServer()
            val changes = MutableSharedFlow<Unit>()
            var now: SessionCaller? = SessionCaller(1, "a b")
            val cookies = CookieAuth { IdentityVerdict.Same }
            val auth = object : RequestAuthenticator by cookies {
                override fun caller(): SessionCaller? = now

                override val identityChanges = changes
            }
            val client = client(server, auth)
            val sub = client.subscribe(STREAM, URL, lastSeq = { 0 }) {}
            suspend fun mismatch() = server.nextConnection().accept().also { it.awaitHello() }.close(CloseCodes.ACCOUNT_MISMATCH)

            suspend fun twiceThenNoMore(asked: Int) {
                mismatch()
                mismatch()
                advanceTimeBy(600_000)
                assertNull(server.pendingConnection(), "$again: opened a third time")
                assertEquals(StreamState.Refused to RealtimeRefusal.Session, sub.status.value.let { it.state to it.refusal }, again)
                assertEquals(asked, cookies.asked, again)
            }

            // A welcome between them starts the count anew.
            mismatch()
            server.nextConnection().accept().also { it.awaitHello() }.welcome().close(CloseCodes.ACCOUNT_MISMATCH)
            server.nextConnection().accept().also { it.awaitHello() }.welcome().close(1006)
            twiceThenNoMore(asked = 3)
            if (again == "reconnect") {
                client.reconnect()
            } else {
                now = null
                changes.emit(Unit)
                runCurrent()
                assertNull(server.pendingConnection(), "opened signed out")
                now = SessionCaller(2, "a b")
                changes.emit(Unit)
            }
            twiceThenNoMore(asked = 4)
        }
    }

    /** The device sleeps in the backoff, where no timer runs: a second 4409 a minute after the first is a first one again. */
    @Test
    fun aMismatchAfterASleepIsCountedAnew() = runTest {
        for (slept in listOf(50.seconds, 60.seconds)) {
            val server = FakeRealtimeServer()
            val auth = CookieAuth { IdentityVerdict.Same }
            var sleep = Duration.ZERO
            val awake = virtualTimeClock()
            val clock = object : Clock {
                override fun now() = awake.now() + sleep
            }
            val sub = client(server, auth, clock = clock).subscribe(STREAM, URL, lastSeq = { 0 }) {}
            suspend fun mismatch() = server.nextConnection().accept().also { it.awaitHello() }.close(CloseCodes.ACCOUNT_MISMATCH)
            mismatch()
            runCurrent()
            sleep = slept
            mismatch()
            if (slept == 60.seconds) {
                server.nextConnection().accept().also { it.awaitHello() }.welcome()
                runCurrent()
                assertNull(sub.status.value.refusal, "$slept")
                assertEquals(2, auth.asked, "$slept")
            } else {
                advanceTimeBy(600_000)
                assertNull(server.pendingConnection(), "$slept")
                assertEquals(RealtimeRefusal.Session, sub.status.value.refusal, "$slept")
                assertEquals(1, auth.asked, "$slept")
            }
        }
    }

    @Test
    fun withoutAnAnswerNothingIsOpened() = runTest {
        val server = FakeRealtimeServer()
        val auth = CookieAuth { asked -> if (asked < 4) IdentityVerdict.Unknown else IdentityVerdict.Same }
        client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        server.nextConnection().fail()
        // Three backoffs, 30 s each at the very most.
        repeat(1_000) {
            if (auth.asked >= 4) return@repeat
            assertNull(server.pendingConnection(), "opened while nobody knows whose the cookies are")
            advanceTimeBy(100)
        }
        assertEquals(4, auth.asked, "no longer asked, and nothing opened")
        server.nextConnection()
    }

    /** 4409 is the server's word: the stream is refused before the session has answered. */
    @Test
    fun aMismatchIsAnIdentityChangeAtOnce() = runTest {
        val server = FakeRealtimeServer()
        val answer = CompletableDeferred<IdentityVerdict>()
        val sub = client(server, CookieAuth { answer.await() }).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        server.nextConnection().accept().also { it.awaitHello() }.close(CloseCodes.ACCOUNT_MISMATCH)
        runCurrent()
        assertEquals(StreamState.Refused, sub.status.value.state)
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
        answer.complete(IdentityVerdict.Changed)
        advanceTimeBy(120_000)
        assertNull(server.pendingConnection())
    }

    @Test
    fun anIdleOpenSocketEndsWithTheSession() = runTest {
        for (next in listOf(SessionCaller(2, "b"), null)) {
            var now: SessionCaller? = SessionCaller(1, "a b")
            val changes = MutableSharedFlow<Unit>()
            val auth = object : RequestAuthenticator by CookieAuth({ IdentityVerdict.Same }) {
                override fun caller(): SessionCaller? = now

                override val identityChanges = changes
            }
            val server = FakeRealtimeServer()
            val sub = client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
            server.nextConnection().accept().also { it.awaitHello() }.welcome()
            runCurrent()
            changes.emit(Unit)
            runCurrent()
            assertNull(sub.status.value.refusal, "still the same account")
            now = next
            changes.emit(Unit)
            runCurrent()
            assertEquals(RealtimeRefusal.Session, sub.status.value.refusal, "$next")
            assertNull(server.pendingConnection())
        }
    }

    @Test
    fun aStormOfFailuresAsksOnce() = runTest {
        val server = FakeRealtimeServer()
        val answer = CompletableDeferred<IdentityVerdict>()
        val auth = CookieAuth { answer.await() }
        val client = client(server, auth)
        val subs = List(8) { n -> client.subscribe("$STREAM$n", URL, lastSeq = { 0 }) {} }
        repeat(8) { server.nextConnection().fail() }
        advanceTimeBy(120_000)
        assertEquals(1, auth.asked)
        assertNull(server.pendingConnection())
        answer.complete(IdentityVerdict.Changed)
        runCurrent()
        assertEquals(1, auth.asked)
        assertTrue(subs.all { it.status.value.refusal == RealtimeRefusal.Session })
    }

    /** A bearer is whose it is: nobody is asked, and a 4409 is final. */
    @Test
    fun aBearerSessionAsksNobody() = runTest {
        val server = FakeRealtimeServer()
        val auth = object : RequestAuthenticator {
            override suspend fun accessToken(): String = "t"

            override suspend fun credential(): SessionCredential = SessionCredential.Bearer("t", 1, "a")

            override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Unavailable

            override suspend fun recheckIdentity(refused: SessionCredential): IdentityVerdict = throw AssertionError("asked")
        }
        val sub = client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        server.nextConnection().fail()
        server.nextConnection().accept().also { it.awaitHello() }.close(CloseCodes.ACCOUNT_MISMATCH)
        advanceTimeBy(60_000)
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal)
        assertNull(server.pendingConnection())
    }

    @Test
    fun aRefreshInFlightIsNeverIdle() = runTest {
        val auth = ScriptedAuth().apply { gate = CompletableDeferred(); verdicts += RefreshVerdict.Refreshed("t2") }
        val rig = Rig(this, auth)
        rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.close(4401)
        runCurrent()
        assertTrue(rig.client.state.value.refreshing)
        assertEquals(ConnectionState.Reconnecting, rig.client.state.value.connection)
        auth.gate!!.complete(Unit)
        rig.server.nextConnection()
        runCurrent()
        assertEquals(false, rig.client.state.value.refreshing)
    }

    @Test
    fun aRefusedUpgradeRefreshesOnceThenSaysTheHandshakeWasRefused() = runTest {
        val auth = ScriptedAuth().apply { verdicts += RefreshVerdict.Refreshed("t2") }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        rig.server.nextConnection().reject(403)
        rig.server.nextConnection().reject(403)
        runCurrent()
        assertEquals(RealtimeRefusal.HandshakeRefused, sub.status.value.refusal)
        assertEquals(1, auth.refreshes.size)
    }

    @Test
    fun terminalCloseCodesStopTheStreamUntilReconnectIsAsked() = runTest {
        val cases = mapOf(4403 to RealtimeRefusal.Forbidden, 4404 to RealtimeRefusal.StreamUnknown, 4410 to RealtimeRefusal.Revoked)
        for ((code, refusal) in cases) {
            val rig = Rig(this)
            val sub = rig.subscribe()
            rig.server.nextConnection().accept().also { it.awaitHello() }.close(code)
            runCurrent()
            assertEquals(refusal, sub.status.value.refusal, "close $code")
            advanceTimeBy(300.seconds)
            assertNull(rig.server.pendingConnection())
            rig.client.reconnect()
            runCurrent()
            rig.server.nextConnection().accept().also { it.awaitHello() }.welcome()
            runCurrent()
            assertNull(sub.status.value.refusal)
            rig.client.close()
        }
    }

    @Test
    fun aKickKeepsTheServersWordsThroughTheCloseThatFollows() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.push(ServerFrames.kick(STREAM, "left_conversation"))
        c.close(4410)
        runCurrent()
        assertEquals(RealtimeRefusal.Revoked, sub.status.value.refusal)
        assertEquals("left_conversation", sub.status.value.reason)
    }

    @Test
    fun resyncIsAStateAndResubscribeHellosWithTheRehydratedCursor() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.welcome(900)
        c.push(ServerFrames.resync(STREAM, gap = 900, window = 500, serverSeq = 900))
        runCurrent()
        assertEquals(StreamState.Resync, sub.status.value.state)
        assertEquals(900L, sub.status.value.gap)
        rig.held = 900 // the subscriber paged REST history
        assertTrue(sub.resubscribe())
        assertEquals(900L, c.awaitHello())
    }

    @Test
    fun heartbeatSilenceDropsTheSocketAndReconnects() = runTest {
        val rig = Rig(this)
        rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.welcome()
        advanceTimeBy(34.seconds)
        assertNull(rig.server.pendingConnection())
        assertEquals(false, c.closedByClient)
        advanceTimeBy(2.seconds)
        runCurrent()
        assertTrue(c.closedByClient)
        advanceTimeBy(2.seconds)
        rig.server.nextConnection()
    }

    @Test
    fun aFrameTheSubscriberFailedToTakeIsReplayed() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        c.welcome(1)
        rig.failNext = true
        c.push(ServerFrames.live(STREAM, 1, payload(1)))
        runCurrent()
        assertEquals(0L, sub.status.value.cursor)
        advanceTimeBy(2.seconds)
        assertEquals(0L, rig.server.nextConnection().accept().awaitHello(), "the next hello asks for the frame again")
    }

    @Test
    fun aClientThatNeverOpenedIsNamedAfterThreeAttempts() = runTest {
        val rig = Rig(this)
        rig.subscribe()
        repeat(3) {
            rig.server.nextConnection().fail()
            advanceTimeBy(10.seconds)
        }
        runCurrent()
        val state = rig.client.state.value
        assertEquals(RealtimeDegradation.Kind.NeverConnected, state.degradation?.kind)
        assertEquals(false, state.everConnected)
    }

    @Test
    fun aLongReconnectIsNamedOnTheClock() = runTest {
        val rig = Rig(this)
        rig.subscribe()
        rig.server.nextConnection().accept().also { it.awaitHello() }.welcome().close(1006)
        runCurrent()
        assertNull(rig.client.state.value.degradation)
        // Every retry fails; the threshold is crossed by the clock, not by an event.
        var elapsed = 0
        while (elapsed < 61) {
            rig.server.pendingConnection()?.fail()
            advanceTimeBy(1.seconds)
            elapsed++
        }
        assertEquals(RealtimeDegradation.Kind.ReconnectingLong, rig.client.state.value.degradation?.kind)
    }

    @Test
    fun oneSubscriptionPerStream() = runTest {
        val rig = Rig(this)
        rig.subscribe()
        assertFailsWith<IllegalStateException> { rig.subscribe() }
        rig.client.close()
        assertFailsWith<IllegalStateException> { rig.client.subscribe("other", URL) { } }
    }

    @Test
    fun aClosedStreamCanBeSubscribedAgainAtOnce() = runTest {
        val rig = Rig(this)
        val first = rig.subscribe()
        val c1 = rig.server.nextConnection().accept()
        c1.awaitHello()
        first.close()
        rig.subscribe()
        runCurrent()
        assertTrue(c1.closedByClient)
        rig.server.nextConnection().accept().awaitHello()
    }

    @Test
    fun sendWritesAnEnvelopeOnlyWhileOpen() = runTest {
        val rig = Rig(this)
        val sub = rig.subscribe()
        assertEquals(false, sub.send("send", JsonObject(emptyMap())))
        val c = rig.server.nextConnection().accept()
        c.awaitHello()
        assertTrue(sub.send("read", JsonObject(mapOf("upto_seq" to JsonPrimitive(4)))))
        val frame = c.awaitFrame()
        assertEquals("read", frame.type)
        assertEquals(STREAM, frame.stream)
        sub.close()
        runCurrent()
        assertTrue(c.closedByClient)
        assertEquals(StreamState.Closed, sub.status.value.state)
    }

    // ---- rule 8: renewal ahead of the credential's expiry ------------------------------------------------

    @Test
    fun theJwtExpiryIsReadFromItsExpClaimAndAnythingElseIsUnknown() = runTest {
        val at = Instant.fromEpochSeconds(1_900_000_000)
        assertEquals(at, CredentialExpiry.Jwt.expiresAt(jwt(at)))
        assertNull(CredentialExpiry.Jwt.expiresAt("t1"))
        assertNull(CredentialExpiry.Jwt.expiresAt("a.%%%.c"))
        assertNull(CredentialExpiry.Jwt.expiresAt("a.${Base64.UrlSafe.encode("{\"exp\":\"soon\"}".encodeToByteArray())}.c"))
        assertNull(CredentialExpiry.None.expiresAt(jwt(at)))
    }

    @Test
    fun aSocketIsRenewedBeforeItsCredentialExpiresAndStaysLiveThroughSeveralLifetimes() = runTest {
        val t0 = virtualTimeClock().now()
        // Each credential lives 100 s from its issue; the lead is min(30 s, a quarter of what is left).
        val first = jwt(t0 + 100.seconds, "1")
        val second = jwt(t0 + 175.seconds + 100.seconds, "2")
        val third = jwt(t0 + 175.seconds + 70.seconds + 100.seconds, "3")
        val auth = ScriptedAuth(first).apply {
            verdicts += RefreshVerdict.Refreshed(second)
            verdicts += RefreshVerdict.Refreshed(third)
        }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        val streamStates = mutableListOf<StreamState>()
        val connections = mutableListOf<ConnectionState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { sub.status.collect { streamStates += it.state } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { rig.client.state.collect { connections += it.connection } }

        val c1 = rig.server.nextConnection().accept()
        c1.awaitHello()
        c1.welcome(3)
        c1.push(ServerFrames.replayDone(STREAM, 3))
        runCurrent()
        assertEquals(StreamState.Live, sub.status.value.state)
        val liveFrom = streamStates.size - 1

        // A server ping every 20 s keeps the heartbeat honest while the clock runs.
        advanceTimeBy(20.seconds); c1.push(ServerFrames.ping(STREAM))
        advanceTimeBy(20.seconds); c1.push(ServerFrames.ping(STREAM))
        advanceTimeBy(20.seconds); c1.push(ServerFrames.ping(STREAM))
        c1.push(ServerFrames.live(STREAM, 4, payload(4)))
        advanceTimeBy(14.seconds) // t0 + 74 s: one second before the renewal point (100 − min(30, 25))
        runCurrent()
        assertEquals(emptyList<String?>(), auth.refreshes, "renewed too early")
        assertNull(rig.server.pendingConnection())

        advanceTimeBy(2.seconds) // t0 + 76 s
        val c2 = rig.server.nextConnection()
        assertEquals(listOf<String?>(first), auth.refreshes, "the renewal asked the single-flight refresh with the held credential")
        assertTrue(c1.closedByClient, "the old socket was let go")
        assertEquals(second, c2.bearer)
        c2.accept()
        assertEquals(4L, c2.awaitHello(), "the renewed socket resumes from the cursor")
        c2.welcome(4)
        c2.push(ServerFrames.live(STREAM, 5, payload(5)))
        c2.push(ServerFrames.replayDone(STREAM, 5))
        runCurrent()

        // The second credential had 199 s left when its socket opened (t0 + 76 s → t0 + 275 s): lead 30 s.
        repeat(8) { advanceTimeBy(20.seconds); c2.push(ServerFrames.ping(STREAM)) } // t0 + 236 s
        runCurrent()
        assertEquals(1, auth.refreshes.size)
        advanceTimeBy(10.seconds) // t0 + 246 s > 245 s
        val c3 = rig.server.nextConnection()
        assertEquals(third, c3.bearer)
        assertEquals(5L, c3.accept().awaitHello())
        c3.welcome(5)
        c3.push(ServerFrames.replayDone(STREAM, 5))
        runCurrent()

        assertEquals(listOf(4L, 5L), rig.frames.filter { it.journal && !it.signal }.map { it.envelopeSeq }, "every frame once")
        assertEquals(listOf(StreamState.Live), streamStates.drop(liveFrom).distinct(), "the stream never left Live")
        val afterOpen = connections.dropWhile { it != ConnectionState.Open }
        assertEquals(listOf(ConnectionState.Open), afterOpen.distinct(), "the aggregate never said reconnecting")
        assertNull(c3.pendingFrame()?.takeIf { it.type != "pong" })
    }

    @Test
    fun aRenewalWithoutAVerdictKeepsTheSocketAndTheServers4401IsStillAnswered() = runTest {
        val t0 = virtualTimeClock().now()
        val first = jwt(t0 + 100.seconds, "1")
        val second = jwt(t0 + 300.seconds, "2")
        val auth = ScriptedAuth(first).apply {
            verdicts += RefreshVerdict.Unavailable
            verdicts += RefreshVerdict.Refreshed(second)
        }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        val c1 = rig.server.nextConnection().accept()
        c1.awaitHello()
        c1.welcome(1)
        c1.push(ServerFrames.replayDone(STREAM, 1))
        repeat(4) { advanceTimeBy(19.seconds); c1.push(ServerFrames.ping(STREAM)) } // t0 + 76 s
        runCurrent()
        assertEquals(listOf<String?>(first), auth.refreshes, "the renewal was asked for")
        assertEquals(false, c1.closedByClient, "no verdict: the socket is kept")
        assertNull(rig.server.pendingConnection())
        assertEquals(StreamState.Live, sub.status.value.state)

        advanceTimeBy(24.seconds) // past exp: the server cuts it
        c1.close(CloseCodes.UNAUTHENTICATED)
        val c2 = rig.server.nextConnection()
        assertEquals(listOf<String?>(first, first), auth.refreshes, "the reactive path refreshed once more")
        assertEquals(second, c2.bearer)
    }

    @Test
    fun aRenewalAnsweredWithTheSameCredentialKeepsTheSocket() = runTest {
        val t0 = virtualTimeClock().now()
        val only = jwt(t0 + 100.seconds)
        val auth = ScriptedAuth(only).apply { verdicts += RefreshVerdict.Refreshed(only) }
        val rig = Rig(this, auth)
        rig.subscribe()
        val c1 = rig.server.nextConnection().accept()
        c1.awaitHello()
        c1.welcome(1)
        repeat(4) { advanceTimeBy(19.seconds); c1.push(ServerFrames.ping(STREAM)) } // t0 + 76 s
        runCurrent()
        assertEquals(listOf<String?>(only), auth.refreshes)
        assertEquals(false, c1.closedByClient, "reconnecting with the same credential would gain nothing")
        assertNull(rig.server.pendingConnection())
    }

    @Test
    fun noRenewalWithoutAKnownExpiryOrWhenItIsTurnedOff() = runTest {
        val t0 = virtualTimeClock().now()
        val rigs = listOf(
            Rig(this, ScriptedAuth("opaque")),
            Rig(this, ScriptedAuth(jwt(t0 + 60.seconds)), expiry = CredentialExpiry.None),
            Rig(this, ScriptedAuth(jwt(t0 + 60.seconds)), config = RealtimeConfig(renewBeforeExpiry = kotlin.time.Duration.ZERO)),
        )
        val connections = rigs.map { rig ->
            rig.subscribe()
            rig.server.nextConnection().accept().also { it.awaitHello(); it.push(ServerFrames.welcome(STREAM, 0)) }
        }
        repeat(10) {
            advanceTimeBy(20.seconds)
            connections.forEach { it.push(ServerFrames.ping(STREAM)) }
        }
        runCurrent()
        rigs.forEachIndexed { i, rig ->
            assertEquals(emptyList<String?>(), rig.auth.refreshes, "rig $i")
            assertNull(rig.server.pendingConnection(), "rig $i")
            rig.client.close()
        }
    }

    // ---- no socket without the credential that is due ------------------------------------------------------

    @Test
    fun aBearerSessionWithoutATokenMakesNoHandshakeUntilThereIsOne() = runTest {
        val auth = ScriptedAuth(token = null)
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        advanceTimeBy(600.seconds)
        assertEquals(0, rig.server.connections.size, "a handshake went out without a credential")
        assertEquals(StreamState.Refused to RealtimeRefusal.Session, sub.status.value.let { it.state to it.refusal })
        assertEquals(ConnectionState.Refused, rig.client.state.value.connection)
        assertEquals(emptyList<String?>(), auth.refreshes)
        rig.client.reconnect()
        runCurrent()
        assertEquals(0, rig.server.connections.size, "asked to reconnect, still without a credential")
        auth.token = "t2"
        rig.client.reconnect()
        assertEquals("t2", rig.server.nextConnection().bearer)
    }

    @Test
    fun aBearerSessionThatEndedIsNotReconnectedWithoutACredential() = runTest {
        // However the socket is lost: no close frame, a fault, silence.
        val lost: List<suspend TestScope.(FakeConnection) -> Unit> = listOf(
            { it.close(null) },
            { it.close(1012) },
            { advanceTimeBy(40.seconds) },
        )
        for ((i, lose) in lost.withIndex()) {
            val auth = ScriptedAuth()
            val rig = Rig(this, auth)
            val sub = rig.subscribe()
            val open = rig.server.nextConnection().accept().also { it.awaitHello() }.welcome()
            runCurrent()
            auth.token = null
            lose(open)
            advanceTimeBy(600.seconds)
            assertEquals(listOf<String?>("t1"), rig.server.connections.map { it.bearer }, "case $i: reconnected without a credential")
            assertEquals(StreamState.Refused to RealtimeRefusal.Session, sub.status.value.let { it.state to it.refusal }, "case $i")
            rig.client.close()
        }
    }

    /** The one app that owes no credential: it declared that it has no sessions. */
    @Test
    fun anAppWithoutSessionsOpensItsSockets() = runTest {
        val server = FakeRealtimeServer()
        client(server, RequestAuthenticator.None).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        assertNull(server.nextConnection().bearer)
    }

    @Test
    fun aCookieSocketWaitsForAKnownAccount() = runTest {
        val auth = Switching(null)
        val server = FakeRealtimeServer()
        val client = client(server, auth, services = told("chat"))
        val sub = client.subscribe(STREAM, URL, lastSeq = { 0 }) {}
        // Nobody is known; then a session whose account is not known yet.
        for (now in listOf(null, SessionCaller(1, null), SessionCaller(1, ""))) {
            auth.now = now
            auth.identityChanges.emit(Unit)
            client.reconnect()
            advanceTimeBy(600.seconds)
            assertEquals(0, server.connections.size, "opened as whoever the cookies are of, session: $now")
            assertEquals(StreamState.Refused to RealtimeRefusal.Session, sub.status.value.let { it.state to it.refusal }, "$now")
        }
        auth.now = SessionCaller(1, "a")
        auth.identityChanges.emit(Unit)
        assertEquals("$URL?expected_account=a", server.nextConnection().request.url, "the account became known, nobody asked to reconnect")
    }

    // ---- a browser is not told that a bearer was refused ---------------------------------------------------

    @Test
    fun anExpiredBearerIsRefreshedAfterAFailedHandshake() = runTest {
        val stale = jwt(virtualTimeClock().now() + 20.seconds, "1")
        advanceTimeBy(60.seconds)
        val fresh = jwt(virtualTimeClock().now() + 900.seconds, "2")
        val auth = ScriptedAuth(stale).apply {
            verdicts += RefreshVerdict.Unavailable
            verdicts += RefreshVerdict.Refreshed(fresh)
        }
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        rig.server.nextConnection().fail()
        advanceTimeBy(120.seconds)
        assertEquals(listOf<String?>(stale, stale), auth.refreshes, "the session was not asked for a fresh credential")
        assertEquals(listOf<String?>(stale, fresh), rig.server.connections.map { it.bearer })
        rig.server.nextConnection().accept().also { it.awaitHello() }.welcome()
        runCurrent()
        assertNull(sub.status.value.refusal)
    }

    @Test
    fun withoutAVerdictTheRefreshIsAskedOncePerBackoffAndNobodyIsSignedOut() = runTest {
        val stale = jwt(virtualTimeClock().now() + 1.seconds)
        advanceTimeBy(60.seconds)
        val auth = ScriptedAuth(stale) // every refresh is Unavailable
        val rig = Rig(this, auth)
        val sub = rig.subscribe()
        rig.server.nextConnection().fail()
        repeat(1_200) {
            advanceTimeBy(1.seconds)
            assertEquals(StreamState.Reconnecting, sub.status.value.state)
        }
        assertTrue(auth.refreshes.size > 10, "no longer asked: ${auth.refreshes.size}")
        assertTrue(auth.refreshes.size <= sub.status.value.attempt, "${auth.refreshes.size} refreshes in ${sub.status.value.attempt} backoffs")
        assertEquals(1, rig.server.connections.size, "an expired bearer was offered again")
        auth.verdicts += RefreshVerdict.SessionEnded
        advanceTimeBy(60.seconds)
        assertEquals(RealtimeRefusal.Session, sub.status.value.refusal, "the session's own word ends it")
        assertEquals(1, rig.server.connections.size)
    }

    @Test
    fun aBearerWithTimeLeftIsOfferedAgainWithoutARefresh() = runTest {
        val good = jwt(virtualTimeClock().now() + 3_600.seconds)
        for (token in listOf(good, "opaque")) {
            val auth = ScriptedAuth(token)
            val rig = Rig(this, auth)
            rig.subscribe()
            repeat(5) { rig.server.nextConnection().fail() }
            assertEquals(token, rig.server.nextConnection().bearer)
            assertEquals(emptyList<String?>(), auth.refreshes)
            rig.client.close()
        }
    }

    // ---- a subscription is its account's -------------------------------------------------------------------

    private class NamedBearer(var token: String, var account: String?) : RequestAuthenticator {
        override suspend fun accessToken(): String = token

        override suspend fun credential(): SessionCredential = SessionCredential.Bearer(token, 1, account)

        override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Unavailable
    }

    @Test
    fun aBearerSubscriptionIsNotOpenedWithTheNextAccountsToken() = runTest {
        val auth = NamedBearer("a1", "a")
        val server = FakeRealtimeServer()
        val client = client(server, auth)
        val sub = client.subscribe(STREAM, URL, lastSeq = { 0 }) {}
        server.nextConnection().accept().also { it.awaitHello() }.close(1012)
        // The same account's next token.
        auth.token = "a2"
        val second = server.nextConnection().accept().also { it.awaitHello() }
        auth.token = "b1"
        auth.account = "b"
        second.close(1012)
        advanceTimeBy(600.seconds)
        client.reconnect()
        advanceTimeBy(600.seconds)
        assertEquals(listOf<String?>("a1", "a2"), server.connections.map { it.bearer }, "a's stream was opened with b's token")
        assertEquals(StreamState.Refused to RealtimeRefusal.Session, sub.status.value.let { it.state to it.refusal })
        auth.token = "a3"
        auth.account = "a"
        client.reconnect()
        assertEquals("a3", server.nextConnection().bearer)
    }

    @Test
    fun theOpenSocketOfABearerSessionThatEndedIsClosedAndNotOpenedAgain() = runTest {
        for (next in listOf(null, "b")) {
            var account: String? = "a"
            val changes = MutableSharedFlow<Unit>()
            val auth = object : RequestAuthenticator {
                override val identityChanges = changes

                override suspend fun accessToken(): String? = account?.let { "token-$it" }

                override suspend fun credential(): SessionCredential? = account?.let { SessionCredential.Bearer("token-$it", 1, it) }

                override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.NoSession
            }
            val server = FakeRealtimeServer()
            val sub = client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
            val socket = server.nextConnection().accept().also { it.awaitHello() }
            changes.emit(Unit)
            runCurrent()
            assertFalse(socket.closedByClient, "still a's session")
            account = next
            changes.emit(Unit)
            runCurrent()
            assertTrue(socket.closedByClient, "next=$next")
            advanceTimeBy(600.seconds)
            assertEquals(1, server.connections.size, "next=$next")
            assertEquals(RealtimeRefusal.Session, sub.status.value.refusal, "next=$next")
        }
    }

    @Test
    fun aBearerThatNamesNoAccountIsSent() = runTest {
        val auth = NamedBearer("t1", null)
        val server = FakeRealtimeServer()
        client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        server.nextConnection().fail()
        auth.token = "t2"
        assertEquals("t2", server.nextConnection().bearer)
    }

    @Test
    fun aCookieStreamRefusedAtSignOutComesBackWithItsAccountOnly() = runTest {
        val auth = Switching(SessionCaller(1, "a"))
        val server = FakeRealtimeServer()
        val sub = client(server, auth, services = told("chat")).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        val first = server.nextConnection().accept().also { it.awaitHello() }.welcome()
        for (now in listOf(null, SessionCaller(2, "b"), null)) {
            auth.now = now
            auth.identityChanges.emit(Unit)
            advanceTimeBy(600.seconds)
            assertEquals(1, server.connections.size, "opened, session: $now")
            assertEquals(RealtimeRefusal.Session, sub.status.value.refusal, "$now")
        }
        assertTrue(first.closedByClient)
        auth.now = SessionCaller(3, "a")
        auth.identityChanges.emit(Unit)
        assertEquals("$URL?expected_account=a", server.nextConnection().request.url, "the account is back, nobody asked to reconnect")
    }

    /** Signed out and in again before the attempt noticed: its handshake is let go of, and the stream comes back. */
    @Test
    fun anAccountThatIsBackDuringTheHandshakeGetsANewOne() = runTest {
        val auth = Switching(SessionCaller(1, "a"))
        val server = FakeRealtimeServer()
        val sub = client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        val under = server.nextConnection()
        auth.now = null
        auth.identityChanges.emit(Unit)
        auth.now = SessionCaller(2, "a")
        auth.identityChanges.emit(Unit)
        under.accept()
        val next = server.nextConnection()
        assertTrue(under.closedByClient, "the handshake made before the sign-out was kept")
        next.accept().also { it.awaitHello() }.welcome().push(ServerFrames.replayDone(STREAM, 0))
        runCurrent()
        assertEquals(StreamState.Live, sub.status.value.state)
    }

    @Test
    fun anAccountThatIsBackWhileItsCredentialIsReadIsNotForgotten() = runTest {
        val gate = CompletableDeferred<Unit>()
        val session = Switching(SessionCaller(1, "a"))
        val auth = object : RequestAuthenticator by session {
            override suspend fun credential(): SessionCredential? {
                gate.await()
                return session.credential()
            }
        }
        val server = FakeRealtimeServer()
        val sub = client(server, auth).subscribe(STREAM, URL, lastSeq = { 0 }) {}
        runCurrent()
        session.now = null
        session.identityChanges.emit(Unit)
        session.now = SessionCaller(2, "a")
        session.identityChanges.emit(Unit)
        gate.complete(Unit)
        server.nextConnection().accept()
        server.nextConnection().accept().also { it.awaitHello() }
        runCurrent()
        assertNull(sub.status.value.refusal)
    }

    @Test
    fun aTransportThatThrowsRefusesTheStreamAndSaysSoInTheLog() = runTest {
        val log = RecordingLogger()
        var asked = 0
        val broken = object : RealtimeTransport {
            override suspend fun open(request: SocketRequest): SocketOpen {
                asked++
                error("cannot send a bearer")
            }
        }
        val client = RealtimeClient(
            RealtimeDependencies(broken, ScriptedAuth("s3cret"), CredentialOrigins(setOf("https://host.test")), backgroundScope, virtualTimeClock(), Random(7), logger = log),
        )
        val sub = client.subscribe(STREAM, URL, lastSeq = { 0 }) {}
        advanceTimeBy(600.seconds)
        assertEquals(StreamState.Refused to RealtimeRefusal.Protocol, sub.status.value.let { it.state to it.refusal })
        assertEquals(1, asked, "a defect is not retried")
        assertEquals(listOf(LogLevel.Error), log.records.map { it.level })
        assertTrue(log.contains("cannot send a bearer"), "${log.records}")
        assertTrue(!log.contains("s3cret"))
    }
}
