@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import stapel.network.ExpectedAccount
import stapel.network.HttpTransport
import stapel.network.NetworkConfig
import stapel.network.NetworkDependencies
import stapel.network.SessionMode
import stapel.network.StapelTransport
import stapel.network.WireBody
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.result.ErrorEnvelope
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.runtime.NetworkStatus
import stapel.session.vault.StoredSession
import stapel.testing.FakeConnectivity
import stapel.testing.SequentialIdGenerator
import stapel.testing.testEnvironment
import stapel.testing.virtualTimeClock
import stapel.wire.AuthRequirement
import stapel.wire.BodyEncoding
import stapel.wire.ErrorDecoder
import stapel.wire.OperationCall
import stapel.wire.OperationKind
import stapel.wire.OperationSpec
import stapel.wire.ResponseKind
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * A request, and a refresh, belong to the session they were begun under, whoever signs in before they end: the real
 * pipeline and session over a wire where the browser's cookies are shared by everything.
 */
class RequestKeepsItsSessionTest {
    private class Arrived(val path: String, val user: String?) {
        override fun toString() = "$path as $user"
    }

    private class World(val test: TestScope, val cookies: Boolean, namesAccount: Boolean = true) : HttpTransport {
        val clock = test.virtualTimeClock()
        val connectivity = FakeConnectivity()

        /** Whose the browser's cookies are: set by the answer to a sign-in or a refresh, when it arrives. */
        var jar: String? = null
        val arrived = mutableListOf<Arrived>()

        /** The answer to the next request of a path waits for its gate; null in it is the server's own answer. */
        val gates = mutableMapOf<String, CompletableDeferred<WireOutcome?>>()
        val vault = RecordingVault()
        private val deps = NetworkDependencies(testEnvironment(), clock, SequentialIdGenerator(), connectivity = connectivity, random = Random(1))
        private val bare = StapelTransport(deps, transport = this)
        val session = SessionManager(
            SessionDependencies(vault, test.backgroundScope, clock, connectivity = connectivity),
            object : TokenRefresher {
                override suspend fun refresh(current: TokenPair) = ask(current.refreshToken)

                override suspend fun refreshCookies() = ask("")

                private suspend fun ask(token: String): RefreshOutcome = when (val r = bare.execute(op(REFRESH, "POST", AuthRequirement.None), OperationCall(body = token))) {
                    is StapelResult.Ok -> RefreshOutcome.Rotated(TokenPair(r.value, "r-${userOf(r.value)}"))
                    is StapelResult.Err -> if (r.error is TransportFailure.Unauthenticated) RefreshOutcome.Rejected(SessionEnd.Expired) else RefreshOutcome.Transient(null)
                }

                override suspend fun cookieStatus(): CookieStatus = when (val r = bare.execute(op(STATUS, "GET", AuthRequirement.None), OperationCall())) {
                    is StapelResult.Ok -> CookieStatus.Live(r.value, SessionKind.Authenticated, accessValid = true, accessExpiresAt = clock.now() + 15.minutes)
                    is StapelResult.Err -> if (r.error is TransportFailure.Unauthenticated) CookieStatus.SignedOut else CookieStatus.Unknown(null)
                }
            },
            SessionConfig(mode = if (cookies) SessionMode.HttpOnlyCookies else SessionMode.BearerTokens),
        )
        val api = StapelTransport(deps, NetworkConfig(expectedAccount = ExpectedAccount().takeIf { namesAccount }), authenticator = session.authenticator, transport = this)

        fun pair(user: String): TokenPair {
            val claims = """{"user_id":"$user","iat":${clock.now().epochSeconds},"exp":${(clock.now() + 15.minutes).epochSeconds}}"""
            return TokenPair("h.${B64.encode(claims.encodeToByteArray())}.s", "r-$user")
        }

        override suspend fun send(request: WireRequest): WireOutcome {
            val path = "/" + request.url.substringAfter("://").substringAfter('/').substringBefore('?')
            val user = when {
                cookies -> jar
                path == REFRESH -> (request.body as WireBody.Bytes).text().trim('"').removePrefix("r-")
                else -> request.header("Authorization")?.removePrefix("Bearer ")?.let(::userOf)
            }
            arrived += Arrived(path, user)
            gates.remove(path)?.await()?.let { return it }
            return when {
                user == null -> refused(401)
                path == REFRESH -> ok(pair(user).accessToken).also { if (cookies) jar = user }
                else -> ok(user)
            }
        }

        override fun close() {}

        suspend fun signIn(user: String, kind: SessionKind = SessionKind.Authenticated) {
            if (cookies) jar = user
            session.adopt(pair(user), kind)
            test.runCurrent()
            assertEquals(user, account)
        }

        suspend fun signOut() {
            if (cookies) jar = null
            session.logout()
            test.runCurrent()
        }

        val account: String?
            get() = when (val now = session.state.value) {
                is SessionState.Authenticated -> now.accountId
                is SessionState.Anonymous -> now.accountId
                else -> null
            }

        fun begin(method: String, auth: AuthRequirement = AuthRequirement.Required, on: CoroutineContext = EmptyCoroutineContext): Deferred<StapelResult<String, TransportFailure>> =
            test.backgroundScope.async(on) { api.execute(op(NOTES, method, auth), OperationCall(body = if (method == "GET") null else "a's")) }

        fun hold(path: String) = CompletableDeferred<WireOutcome?>().also { gates[path] = it }

        /** As whom the server took the requests that are not the session's own. */
        val notes: List<String?> get() = arrived.filter { it.path == NOTES }.map { it.user }
    }

    /** From one session to the next; the person of the first is always `a`. */
    private enum class Change(val next: String, val signsOut: Boolean, val from: SessionKind = SessionKind.Authenticated) {
        OutAndIn("b", true),
        Direct("b", false),
        SamePersonAgain("a", true),
        GuestToMember("b", false, SessionKind.Anonymous),
        GuestKeepsItsId("a", false, SessionKind.Anonymous),
    }

    private suspend fun World.begun(change: Change) = apply {
        session.restore()
        signIn("a", change.from)
        arrived.clear()
    }

    private suspend fun World.make(change: Change) {
        if (change.signsOut) signOut()
        signIn(change.next)
    }

    private suspend fun ended(call: Deferred<StapelResult<String, TransportFailure>>, what: String) {
        assertIs<TransportFailure.Unauthenticated>(assertIs<StapelResult.Err<TransportFailure>>(call.await(), what).error, what)
    }

    // ---- 1: the refusal of an earlier session's request --------------------------------------------------------------

    private fun lateRefusal(cookies: Boolean) = runTest {
        for (change in Change.entries) for (method in listOf("GET", "POST")) for (auth in listOf(AuthRequirement.Required, AuthRequirement.Optional)) {
            val case = "$change $method $auth"
            val world = World(this, cookies).begun(change)
            val gate = world.hold(NOTES)
            val call = world.begin(method, auth)
            runCurrent()
            world.make(change)
            gate.complete(refused(401))
            runCurrent()
            assertEquals(listOf<String?>("a"), world.notes, "$case: repeated")
            assertEquals(0, world.arrived.count { it.path == REFRESH }, "$case: the next session was refreshed for it")
            ended(call, case)
            assertEquals(change.next, world.account, case)
        }
    }

    @Test
    fun aRefusedRequestIsNotRepeatedInTheNextSessionWithABearer() = lateRefusal(cookies = false)

    @Test
    fun aRefusedRequestIsNotRepeatedInTheNextSessionWithCookies() = lateRefusal(cookies = true)

    // ---- 2: begun, and not sent yet ----------------------------------------------------------------------------------

    /** How the refresh a request waits for ends. */
    private enum class Ending(val answer: WireOutcome?) { Answered(null), Lost(LOST), ServerError(refused(502)) }

    /** Another tab of the browser, or another window over the same store, signs in as `b`; this one is told by the person's return. */
    private suspend fun World.otherTab() {
        if (cookies) jar = "b" else vault.record = StoredSession(pair("b"), SessionKind.Authenticated)
        session.recheck()
        test.runCurrent()
        assertEquals(if (cookies) "b" else "a", account)
    }

    private fun waitsForRefresh(cookies: Boolean, ending: Ending, auth: AuthRequirement = AuthRequirement.Required) = runTest {
        val wrong = mutableListOf<String>()
        // With and without the expected-account header: what keeps a write back must not depend on it.
        for (names in listOf(true, false)) for (change in Change.entries.filter { it.next == "b" } + null) for (method in listOf("GET", "POST")) {
            val case = "${change ?: "OtherTab"} $method header=$names"
            val world = World(this, cookies, names).begun(change ?: Change.Direct)
            advanceTimeBy(15.minutes - 5.seconds)
            val gate = world.hold(REFRESH)
            val call = world.begin(method, auth)
            runCurrent()
            assertEquals(emptyList(), world.notes, "$case: it waits for the refresh")
            if (change != null) world.make(change) else world.otherTab()
            gate.complete(ending.answer)
            advanceTimeBy(1.seconds)
            // A bearer session is not told of another window's: it goes on, and as itself.
            val goesOn = change == null && !cookies
            val error = (call.await() as? StapelResult.Err)?.error
            if ("b" in world.notes) wrong += "$case: sent as the next person"
            if (cookies && world.notes.isNotEmpty()) wrong += "$case: sent with whatever cookies there are"
            if (!goesOn && world.notes.any { it != null }) wrong += "$case: sent after its session"
            if (!goesOn && (cookies || auth == AuthRequirement.Required) && error !is TransportFailure.Unauthenticated) wrong += "$case: ended with $error"
            if (world.account != if (goesOn) "a" else "b") wrong += "$case: ${world.account} is signed in"
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun aRequestThatWaitsForAnAnsweredRefreshEndsWithItsSessionWithABearer() = waitsForRefresh(cookies = false, Ending.Answered)

    @Test
    fun aRequestThatWaitsForAnAnsweredRefreshEndsWithItsSessionWithCookies() = waitsForRefresh(cookies = true, Ending.Answered)

    @Test
    fun aRequestThatWaitsForALostRefreshEndsWithItsSessionWithABearer() = waitsForRefresh(cookies = false, Ending.Lost)

    @Test
    fun aRequestThatWaitsForALostRefreshEndsWithItsSessionWithCookies() = waitsForRefresh(cookies = true, Ending.Lost)

    @Test
    fun aRequestThatWaitsForAFailingServerEndsWithItsSessionWithABearer() = waitsForRefresh(cookies = false, Ending.ServerError)

    @Test
    fun aRequestThatWaitsForAFailingServerEndsWithItsSessionWithCookies() = waitsForRefresh(cookies = true, Ending.ServerError)

    @Test
    fun anOptionalRequestThatWaitsForAnAnsweredRefreshIsNotTheNextPersonsWithABearer() = waitsForRefresh(cookies = false, Ending.Answered, AuthRequirement.Optional)

    @Test
    fun anOptionalRequestThatWaitsForAnAnsweredRefreshEndsWithItsSessionWithCookies() = waitsForRefresh(cookies = true, Ending.Answered, AuthRequirement.Optional)

    @Test
    fun anOptionalRequestThatWaitsForALostRefreshEndsWithItsSessionWithCookies() = waitsForRefresh(cookies = true, Ending.Lost, AuthRequirement.Optional)

    /** Nobody else came: the request goes out in its session, renewed or not. */
    @Test
    fun aRequestGoesOnInItsOwnSessionHoweverTheRefreshEnds() = runTest {
        for (cookies in listOf(true, false)) for (ending in Ending.entries) for (method in listOf("GET", "POST")) {
            val world = World(this, cookies).begun(Change.Direct)
            advanceTimeBy(15.minutes - 5.seconds)
            val gate = world.hold(REFRESH)
            val call = world.begin(method)
            runCurrent()
            gate.complete(ending.answer)
            advanceTimeBy(1.seconds)
            assertIs<StapelResult.Ok<String>>(call.await(), "cookies=$cookies $ending $method")
            assertEquals(listOf<String?>("a"), world.notes)
        }
    }

    /** What is open to everybody stays so: for a guest, for nobody, and for a person who signed out while it waited. */
    @Test
    fun anOptionalReadOfAVisitorGoesOut() = runTest {
        for (cookies in listOf(true, false)) {
            val nobody = World(this, cookies)
            nobody.session.restore()
            nobody.arrived.clear()
            nobody.begin("GET", AuthRequirement.Optional)
            runCurrent()
            assertEquals(listOf<String?>(null), nobody.notes, "cookies=$cookies: nobody is signed in")
            for (ending in Ending.entries) for (leaves in listOf(true, false)) {
                val case = "cookies=$cookies $ending leaves=$leaves"
                val world = World(this, cookies).begun(if (leaves) Change.Direct else Change.GuestToMember)
                advanceTimeBy(15.minutes - 5.seconds)
                val gate = world.hold(REFRESH)
                world.begin("GET", AuthRequirement.Optional)
                runCurrent()
                if (leaves) world.signOut()
                gate.complete(if (leaves && ending == Ending.Answered) refused(401) else ending.answer)
                advanceTimeBy(1.seconds)
                assertEquals(listOf(if (leaves) null else "a"), world.notes, case)
            }
        }
    }

    private fun waitsForRetry(cookies: Boolean) = runTest {
        for (change in Change.entries) for (method in listOf("GET", "POST")) {
            val case = "$change $method"
            val world = World(this, cookies).begun(change)
            world.hold(NOTES).complete(WireOutcome.Failure(TransportFailure.ConnectionFailed("no route"), requestSent = false))
            val call = world.begin(method)
            runCurrent()
            assertEquals(listOf<String?>("a"), world.notes, case)
            world.make(change)
            advanceTimeBy(1.minutes)
            assertEquals(listOf<String?>("a"), world.notes, "$case: tried again in the next session")
            ended(call, case)
        }
    }

    @Test
    fun aRequestInItsRetryPauseEndsWithItsSessionWithABearer() = waitsForRetry(cookies = false)

    @Test
    fun aRequestInItsRetryPauseEndsWithItsSessionWithCookies() = waitsForRetry(cookies = true)

    private fun offline(cookies: Boolean) = runTest {
        val world = World(this, cookies).begun(Change.Direct)
        world.connectivity.set(NetworkStatus.Offline)
        val call = world.begin("POST")
        runCurrent()
        assertIs<TransportFailure.Offline>(assertIs<StapelResult.Err<TransportFailure>>(call.await()).error)
        world.signIn("b")
        world.connectivity.set(NetworkStatus.Online())
        advanceTimeBy(1.minutes)
        assertEquals(emptyList(), world.notes, "a request made offline is not kept")
    }

    @Test
    fun aRequestMadeOfflineIsNotKeptForTheNextPersonWithABearer() = offline(cookies = false)

    @Test
    fun aRequestMadeOfflineIsNotKeptForTheNextPersonWithCookies() = offline(cookies = true)

    /** A main thread with something else to do. */
    private class Busy : CoroutineDispatcher() {
        private val due = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) = due.addLast(block)

        fun run() {
            while (due.isNotEmpty()) due.removeFirst().run()
        }
    }

    /** The refresh was answered in time; its caller gets to run only when the next person is signed in. */
    private fun resumesLate(cookies: Boolean) = runTest {
        for (names in listOf(true, false)) for (method in listOf("GET", "POST")) {
            val world = World(this, cookies, names).begun(Change.Direct)
            advanceTimeBy(15.minutes - 5.seconds)
            val gate = world.hold(REFRESH)
            val main = Busy()
            val call = world.begin(method, on = main)
            main.run()
            runCurrent()
            gate.complete(null)
            runCurrent()
            assertEquals(emptyList(), world.notes)
            world.signIn("b")
            repeat(20) {
                main.run()
                runCurrent()
            }
            assertEquals(emptyList(), world.notes.filter { it == "b" }, "$method: sent as the next person")
            ended(call, method)
        }
    }

    @Test
    fun aCallerThatResumesLateIsNotTheNextPersonWithABearer() = resumesLate(cookies = false)

    @Test
    fun aCallerThatResumesLateIsNotTheNextPersonWithCookies() = resumesLate(cookies = true)

    // ---- 3: the refresh of an earlier session ------------------------------------------------------------------------

    private fun lateRefresh(cookies: Boolean, answer: WireOutcome?) = runTest {
        for (change in Change.entries.filter { it.next == "b" }) {
            val world = World(this, cookies).begun(change)
            advanceTimeBy(15.minutes - 5.seconds)
            val gate = world.hold(REFRESH)
            world.begin("GET")
            runCurrent()
            world.make(change)
            gate.complete(answer)
            advanceTimeBy(1.minutes)
            assertEquals("b", world.account, "$change: whose session is shown")
            if (cookies) {
                assertEquals(world.account, world.jar, "$change: the session shown and the browser's cookies are two persons'")
            } else {
                assertEquals("r-b", world.vault.record?.tokens?.refreshToken, "$change: whose tokens are stored")
                assertEquals("b", userOf(world.session.accessToken()!!), "$change")
            }
            assertIs<StapelResult.Ok<String>>(world.begin("POST").await())
            assertEquals("b", world.notes.last(), "$change: the next person's write is carried out as somebody else")
        }
    }

    @Test
    fun aRefreshAnsweredAfterTheNextSignInChangesNothingOfItWithABearer() = lateRefresh(cookies = false, answer = null)

    @Test
    fun aRefreshRefusedAfterTheNextSignInChangesNothingOfItWithABearer() = lateRefresh(cookies = false, answer = refused(401))

    @Test
    fun aRefreshRefusedAfterTheNextSignInChangesNothingOfItWithCookies() = lateRefresh(cookies = true, answer = refused(401))

    private companion object {
        const val NOTES = "/notes/api/v1/notes/"
        const val REFRESH = "/auth/api/v1/token/refresh/"
        const val STATUS = "/auth/api/v1/jwt/status/"
        val B64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        val LOST = WireOutcome.Failure(TransportFailure.ConnectionFailed("lost"), requestSent = true)

        fun userOf(token: String): String = B64.decode(token.split('.')[1]).decodeToString().substringAfter("\"user_id\":\"").substringBefore('"')

        fun ok(text: String) = WireOutcome.Response(200, emptyList(), "\"$text\"".encodeToByteArray())

        fun refused(status: Int) = WireOutcome.Response(status, emptyList(), """{"localizable_error":"error.$status.x","params":{}}""".encodeToByteArray())

        fun op(path: String, method: String, auth: AuthRequirement): OperationSpec<String, String, TransportFailure> = OperationSpec(
            id = "op$path", module = path.split('/')[1], method = method, path = path, kind = if (method == "GET") OperationKind.Query else OperationKind.Mutation, auth = auth,
            bodyEncoding = if (method == "GET") BodyEncoding.None else BodyEncoding.Json, body = if (method == "GET") null else String.serializer(),
            responseKind = ResponseKind.Json, success = mapOf(200 to String.serializer()),
            errors = object : ErrorDecoder<TransportFailure> {
                override fun domain(envelope: ErrorEnvelope): TransportFailure = TransportFailure.HttpStatus(envelope)

                override fun transport(failure: TransportFailure): TransportFailure = failure
            },
        )
    }
}
