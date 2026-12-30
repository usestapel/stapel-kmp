@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
    private class Arrived(val path: String, val user: String?, val named: String?) {
        override fun toString() = "$path as $user"
    }

    /** [checks]: the server compares the account a request names with the one its cookies belong to. */
    private class World(val test: TestScope, val cookies: Boolean, namesAccount: Boolean = true, val checks: Boolean = false) : HttpTransport {
        val clock = test.virtualTimeClock()
        val connectivity = FakeConnectivity()

        /** Whose the browser's cookies are: set by the answer to a sign-in or a refresh, when it arrives. */
        var jar: String? = null
        val arrived = mutableListOf<Arrived>()

        /** The notes are open to everybody. */
        var open = false

        /** The access cookie ran out: a request that names the account is refused, one that does not is a visitor's. */
        var expired = false

        /** What every refresh is answered, instead of the server's own answer. */
        var refreshAnswer: WireOutcome? = null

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
        val api = StapelTransport(deps, NetworkConfig(expectedAccount = ExpectedAccount(services = if (checks) mapOf("notes" to true) else emptyMap()).takeIf { namesAccount }), authenticator = session.authenticator, transport = this)

        private var issued = 0

        fun pair(user: String): TokenPair {
            val claims = """{"user_id":"$user","n":${++issued},"iat":${clock.now().epochSeconds},"exp":${(clock.now() + 15.minutes).epochSeconds}}"""
            return TokenPair("h.${B64.encode(claims.encodeToByteArray())}.s", "r-$user")
        }

        override suspend fun send(request: WireRequest): WireOutcome {
            val path = "/" + request.url.substringAfter("://").substringAfter('/').substringBefore('?')
            val user = when {
                expired && path != REFRESH -> null
                cookies -> jar
                path == REFRESH -> (request.body as WireBody.Bytes).text().trim('"').removePrefix("r-")
                else -> request.header("Authorization")?.removePrefix("Bearer ")?.let(::userOf)
            }
            val named = request.header(ExpectedAccount.DEFAULT_HEADER)
            arrived += Arrived(path, user, named)
            gates.remove(path)?.await()?.let { return it }
            if (path == REFRESH) refreshAnswer?.let { return it }
            return when {
                expired && named != null && path != REFRESH -> refused(401)
                checks && named != null && named != user -> refused(409, ExpectedAccount.DEFAULT_MISMATCH_CODE)
                user == null -> if (open && path == NOTES) ok("everybody's") else refused(401)
                path == REFRESH -> ok(pair(user).accessToken).also { if (cookies) jar = user }.also { expired = false }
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

        /** The accounts those requests named. */
        val names: List<String?> get() = arrived.filter { it.path == NOTES }.map { it.named }
    }

    /** From one session to the next; the person of the first is always `a`. */
    private enum class Change(val next: String, val signsOut: Boolean, val from: SessionKind = SessionKind.Authenticated) {
        OutAndIn("b", true),
        Direct("b", false),
        SamePersonAgain("a", true),
        GuestToMember("b", false, SessionKind.Anonymous),
        GuestKeepsItsId("a", false, SessionKind.Anonymous);

        /** The same person, who never left: what was begun before goes on. */
        val goesOn: Boolean get() = next == "a" && !signsOut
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
            assertEquals(if (change.goesOn) listOf<String?>("a", "a") else listOf("a"), world.notes, case)
            assertEquals(0, world.arrived.count { it.path == REFRESH }, "$case: the next session was refreshed for it")
            if (change.goesOn) assertIs<StapelResult.Ok<String>>(call.await(), case) else ended(call, case)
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

    /**
     * Who is shown once the answer to a refresh has set the first person's cookies again, over those of the next one. Null: another tab.
     * Who was signed out of, or replaced from elsewhere, never comes back by it; the next one's cookies are gone.
     */
    private fun Change?.afterLateAnswer(): String? = when (this) {
        Change.OutAndIn, null -> null
        Change.Direct, Change.GuestToMember, Change.SamePersonAgain, Change.GuestKeepsItsId -> "a"
    }

    private fun waitsForRefresh(cookies: Boolean, ending: Ending, auth: AuthRequirement = AuthRequirement.Required) = runTest {
        val wrong = mutableListOf<String>()
        // With and without the expected-account header: what keeps a write back must not depend on it.
        for (names in listOf(true, false)) for (change in Change.entries + null) for (method in listOf("GET", "POST")) {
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
            val goesOn = change?.goesOn ?: !cookies
            // Without its token a bearer's request is nobody's, and what is open to everybody is asked for as nobody.
            val asNobody = !goesOn && !cookies && auth == AuthRequirement.Optional
            val expected = if (goesOn) listOf("a") else if (asNobody) listOf(null) else emptyList()
            val result = call.await()
            if (world.notes != expected) wrong += "$case: sent as ${world.notes}"
            if (goesOn != (result is StapelResult.Ok)) wrong += "$case: ended with $result"
            if (!goesOn && (result as? StapelResult.Err)?.error !is TransportFailure.Unauthenticated) wrong += "$case: ended with $result"
            val shown = if (goesOn) "a" else if (cookies && ending == Ending.Answered) change.afterLateAnswer() else change?.next ?: "b"
            if (world.account != shown) wrong += "$case: ${world.account} is signed in"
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

    /** What is open to everybody, asked as a person whose access cookie ran out: the server refuses it for the person it names. */
    @Test
    fun aPublicReadWithAnExpiredAccessCookieIsRenewedOrAVisitors() = runTest {
        for (answer in listOf(null, refused(401), noRoute())) for (method in listOf("GET", "POST")) {
            val case = "$method, refresh: $answer"
            val world = World(this, cookies = true, checks = true).begun(Change.Direct).apply { open = true }
            world.arrived.clear()
            world.expired = true
            world.refreshAnswer = answer
            val call = world.begin(method, AuthRequirement.Optional)
            advanceTimeBy(1.minutes)
            val result = call.await()
            when {
                answer == null -> {
                    assertEquals("a", assertIs<StapelResult.Ok<String>>(result, case).value, case)
                    assertEquals(listOf<String?>("a", "a"), world.names, case)
                    assertEquals(1, world.arrived.count { it.path == REFRESH }, case)
                }
                answer is WireOutcome.Response -> {
                    assertEquals(SessionEnd.Expired, assertIs<SessionState.Unauthenticated>(world.session.state.value, case).cause, case)
                    if (method == "GET") {
                        assertEquals("everybody's", assertIs<StapelResult.Ok<String>>(result, case).value, case)
                        assertEquals(listOf("a", null), world.names, case)
                    } else {
                        assertIs<TransportFailure.Unauthenticated>(assertIs<StapelResult.Err<TransportFailure>>(result, case).error, case)
                        assertEquals(listOf<String?>("a"), world.names, case)
                    }
                }
                else -> {
                    assertIs<TransportFailure.ConnectionFailed>(assertIs<StapelResult.Err<TransportFailure>>(result, case).error, case)
                    assertEquals(listOf<String?>("a"), world.names, case)
                    assertEquals("a", world.account, case)
                }
            }
        }
    }

    private fun noRoute() = WireOutcome.Failure(TransportFailure.ConnectionFailed("no route"), requestSent = false)

    /** Its session ended while it waited and it went out as nobody's: whoever signs in before it is tried again, it is not theirs. */
    @Test
    fun aRequestBegunUnderASessionIsTiedToNoOtherOnAnyAttempt() = runTest {
        val wrong = mutableListOf<String>()
        for (cookies in listOf(true, false)) for (next in listOf("b", "a")) for (method in if (cookies) listOf("GET") else listOf("GET", "POST")) {
            val case = "cookies=$cookies $method then $next"
            val world = World(this, cookies).begun(Change.Direct).apply { open = true }
            advanceTimeBy(15.minutes - 5.seconds)
            val gate = world.hold(REFRESH)
            val call = world.begin(method, AuthRequirement.Optional)
            runCurrent()
            world.signOut()
            world.hold(NOTES).complete(noRoute())
            gate.complete(refused(401))
            runCurrent()
            assertEquals(listOf<String?>(null), world.notes, "$case: it goes out as nobody's")
            world.signIn(next)
            advanceTimeBy(1.minutes)
            // The browser would put the next person's cookies on it; a request without a token stays nobody's.
            val expected = if (cookies) listOf<String?>(null) else listOf(null, null)
            if (world.notes != expected) wrong += "$case: ${world.notes}"
            if (cookies) ended(call, case) else assertIs<StapelResult.Ok<String>>(call.await(), case)
        }
        assertEquals(emptyList(), wrong)
    }

    /** Begun by nobody, a request has no session to keep: it goes on, as whoever is signed in when it is tried again. */
    @Test
    fun aVisitorsRequestGoesOnAfterTheVisitorSignedIn() = runTest {
        for (cookies in listOf(true, false)) for (method in listOf("GET", "POST")) {
            val world = World(this, cookies)
            world.session.restore()
            world.hold(NOTES).complete(noRoute())
            val call = world.begin(method, AuthRequirement.Optional)
            runCurrent()
            assertEquals(listOf<String?>(null), world.notes)
            world.signIn("b")
            advanceTimeBy(1.minutes)
            assertEquals(listOf(null, "b"), world.notes, "cookies=$cookies $method")
            assertIs<StapelResult.Ok<String>>(call.await(), "cookies=$cookies $method")
        }
    }

    /** While the session is being left, what is open to everybody is asked for as nobody, and nothing waits for the hooks. */
    @Test
    fun anOptionalReadBegunWhileTheSessionIsLeftGoesOutUnnamed() = runTest {
        for (cookies in listOf(true, false)) {
            val world = World(this, cookies, checks = true).begun(Change.Direct).apply { open = true }
            val done = CompletableDeferred<Unit>()
            var own: StapelResult<String, TransportFailure>? = null
            world.session.registerLogoutHook(object : LogoutHook {
                override suspend fun onSessionEnd(cause: SessionEnd) {
                    own = world.begin("GET", AuthRequirement.Optional).await()
                    done.await()
                }
            })
            if (cookies) world.jar = null
            backgroundScope.launch { world.session.logout() }
            runCurrent()
            assertIs<StapelResult.Ok<String>>(own, "cookies=$cookies: a hook's own")
            assertEquals("a", world.account, "the hooks are still running")
            assertIs<StapelResult.Ok<String>>(world.begin("GET", AuthRequirement.Optional).await(), "cookies=$cookies")
            assertEquals(listOf<String?>(null, null), world.notes)
            assertEquals(listOf<String?>(null, null), world.names)
            done.complete(Unit)
        }
    }

    /** The next person's cookies are there before their session is named: nothing of the former one's goes out with them. */
    @Test
    fun anOptionalReadThatWaitsEndsWhileTheNextPersonIsBeingNamed() = runTest {
        for (here in listOf(true, false)) for (hook in listOf("end", "start")) {
            val case = "signed in here=$here, in the $hook hooks"
            val world = World(this, cookies = true).begun(Change.Direct).apply { open = true }
            advanceTimeBy(15.minutes - 5.seconds)
            val gate = world.hold(REFRESH)
            val call = world.begin("GET", AuthRequirement.Optional)
            runCurrent()
            val room = CompletableDeferred<Unit>()
            if (hook == "end") world.session.registerLogoutHook { room.await() } else world.session.registerStartHook { room.await() }
            world.jar = "b"
            backgroundScope.launch { if (here) world.session.adopt(world.pair("b"), SessionKind.Authenticated) else world.session.recheck() }
            runCurrent()
            gate.complete(LOST)
            runCurrent()
            assertEquals(emptyList(), world.notes, case)
            ended(call, case)
            room.complete(Unit)
            runCurrent()
            assertEquals("b", world.account, case)
        }
    }

    // ---- what the server refuses -------------------------------------------------------------------------------------

    /** The cookies became another person's after the last look and before the browser sent it: the server is told whose it is. */
    @Test
    fun aRequestThatArrivesWithAnotherPersonsCookiesIsRefusedAndEnds() = runTest {
        for (method in listOf("GET", "POST")) for (auth in listOf(AuthRequirement.Required, AuthRequirement.Optional)) for (next in listOf("b", null)) {
            val case = "$method $auth $next"
            val world = World(this, cookies = true, checks = true).begun(Change.Direct)
            world.jar = next
            val call = world.begin(method, auth)
            advanceTimeBy(1.seconds)
            assertEquals(listOf<String?>("a"), world.names, "$case: named, and sent once")
            ended(call, case)
            assertEquals(next, world.account, "$case: the session follows the cookies")
        }
    }

    /** Refused although it is still the same person: repeated once, and not for ever. */
    @Test
    fun aRefusedRequestOfTheSamePersonIsRepeatedOnce() = runTest {
        for (method in listOf("GET", "POST")) for (auth in listOf(AuthRequirement.Required, AuthRequirement.Optional)) {
            val world = World(this, cookies = true, checks = true).begun(Change.Direct)
            world.hold(NOTES).complete(refused(409, ExpectedAccount.DEFAULT_MISMATCH_CODE))
            assertIs<StapelResult.Ok<String>>(world.begin(method, auth).await(), "$method $auth")
            assertEquals(listOf<String?>("a", "a"), world.names)
        }
    }

    @Test
    fun aBearersReadsNameNobodyForTheirTokenDoes() = runTest {
        val world = World(this, cookies = false, checks = true).begun(Change.Direct)
        for (auth in listOf(AuthRequirement.Required, AuthRequirement.Optional)) world.begin("GET", auth).await()
        assertEquals(listOf<String?>(null, null), world.names)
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
            assertEquals(if (change.goesOn) listOf<String?>("a", "a") else listOf("a"), world.notes, case)
            if (change.goesOn) assertIs<StapelResult.Ok<String>>(call.await(), case) else ended(call, case)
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

    // ---- 5: a sign-in over a known person ----------------------------------------------------------------------------

    /** What an app that follows the hooks is told, and what it shows, in order. */
    private fun World.journal(): MutableList<String> = mutableListOf<String>().also { journal ->
        session.registerLogoutHook { journal += "end" }
        session.registerStartHook { journal += "start $it" }
        test.backgroundScope.launch(UnconfinedTestDispatcher(test.testScheduler)) { session.state.collect { journal += "shown $account" } }
        journal.clear()
    }

    /** The answer sets the browser's cookies, whoever is signed in by then: what is shown follows them, or they are the next person's. */
    @Test
    fun aRefreshAnsweredAfterTheNextSignInLeavesOnePersonInTheAppAndInTheCookies() = runTest {
        for (change in Change.entries.filter { it.next == "b" }) {
            val world = World(this, cookies = true).begun(change)
            advanceTimeBy(15.minutes - 5.seconds)
            val gate = world.hold(REFRESH)
            world.begin("GET")
            runCurrent()
            world.make(change)
            world.jar = "a"
            gate.complete(ok(world.pair("a").accessToken))
            advanceTimeBy(1.minutes)
            assertEquals(change.afterLateAnswer(), world.account, "$change")
        }
    }

    /** A code, or a QR whose answer holds the pair: the app adopts it. */
    @Test
    fun aGuestWhoSignsInToAnExistingAccountIsToldAsAChangeOfPerson() = runTest {
        for (cookies in listOf(true, false)) for (from in listOf(SessionKind.Anonymous, SessionKind.Authenticated)) {
            val world = World(this, cookies)
            world.session.restore()
            world.signIn("a", from)
            val journal = world.journal()
            world.signIn("b")
            assertEquals(listOf("end", "start b", "shown b"), journal, "cookies=$cookies from $from")
        }
    }

    /** The server set the cookies itself: a QR confirmed elsewhere, a return from a provider, a sign-in in another tab. */
    @Test
    fun aGuestWhoseCookiesBecomeAnExistingAccountsIsToldAsAChangeOfPerson() = runTest {
        for (from in listOf(SessionKind.Anonymous, SessionKind.Authenticated)) {
            val world = World(this, cookies = true)
            world.session.restore()
            world.signIn("a", from)
            val journal = world.journal()
            world.otherTab()
            assertEquals(listOf("end", "shown null", "start b", "shown b"), journal, "from $from")
        }
    }

    @Test
    fun aGuestRaisedToAMemberUnderTheSameIdIsNoChangeOfPerson() = runTest {
        for (cookies in listOf(true, false)) {
            val world = World(this, cookies).begun(Change.GuestKeepsItsId)
            val journal = world.journal()
            world.signIn("a")
            if (cookies) world.session.recheck()
            runCurrent()
            assertEquals(listOf("shown a"), journal, "cookies=$cookies")
        }
    }

    /** The session ended on this page: its cookies were gone, or the person signed out. Somebody signs in in another tab. */
    private suspend fun World.foundAfterNobody(user: String, signsOut: Boolean) {
        jar = null
        if (signsOut) session.logout() else session.recheck()
        test.runCurrent()
        assertEquals(null, account)
        jar = user
        session.recheck()
        test.runCurrent()
    }

    @Test
    fun anotherPersonFoundAfterASessionEndedIsAnnouncedBeforeBeingShown() = runTest {
        for (signsOut in listOf(false, true)) for (from in listOf(SessionKind.Anonymous, SessionKind.Authenticated)) {
            val world = World(this, cookies = true)
            world.session.restore()
            world.signIn("a", from)
            val journal = world.journal()
            world.foundAfterNobody("b", signsOut)
            assertEquals(listOf("end", "shown null", "start b", "shown b"), journal, "signsOut=$signsOut from $from")
        }
    }

    /** No start hook: it is no other account than the last one. What the end erased stays erased. */
    @Test
    fun theSamePersonFoundAgainAfterASessionEndedIsShownWithoutAStartHook() = runTest {
        for (signsOut in listOf(false, true)) {
            val world = World(this, cookies = true).begun(Change.Direct)
            val journal = world.journal()
            world.foundAfterNobody("a", signsOut)
            assertEquals(listOf("end", "shown null", "shown a"), journal, "signsOut=$signsOut")
        }
    }

    /** What the hooks were told of ends with the logout hooks, and nobody is shown. */
    @Test
    fun aSignOutWhileTheNextPersonIsAnnouncedWins() = runTest {
        val world = World(this, cookies = true).begun(Change.Direct)
        val journal = world.journal()
        val room = CompletableDeferred<Unit>()
        world.session.registerStartHook { room.await() }
        world.jar = null
        world.session.recheck()
        runCurrent()
        world.jar = "b"
        backgroundScope.launch { world.session.recheck() }
        runCurrent()
        assertEquals(listOf("end", "shown null", "start b"), journal)
        world.signOut()
        room.complete(Unit)
        runCurrent()
        assertEquals(null, world.account)
        assertEquals(listOf("end"), journal.drop(3).filter { it != "shown null" })
    }

    private companion object {
        const val NOTES = "/notes/api/v1/notes/"
        const val REFRESH = "/auth/api/v1/token/refresh/"
        const val STATUS = "/auth/api/v1/jwt/status/"
        val B64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        val LOST = WireOutcome.Failure(TransportFailure.ConnectionFailed("lost"), requestSent = true)

        fun userOf(token: String): String = B64.decode(token.split('.')[1]).decodeToString().substringAfter("\"user_id\":\"").substringBefore('"')

        fun ok(text: String) = WireOutcome.Response(200, emptyList(), "\"$text\"".encodeToByteArray())

        fun refused(status: Int, code: String = "error.$status.x") = WireOutcome.Response(status, emptyList(), """{"localizable_error":"$code","params":{}}""".encodeToByteArray())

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
