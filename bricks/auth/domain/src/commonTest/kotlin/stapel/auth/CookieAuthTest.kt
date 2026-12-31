package stapel.auth

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.auth.api.AuthApiClient
import stapel.auth.api.model.EmailAuthRequest
import stapel.auth.api.model.EmailAuthVerify
import stapel.auth.api.model.PhoneAuthRequest
import stapel.auth.api.model.PhoneAuthVerify
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.JWTStatus
import stapel.auth.api.model.JWTStatusTokens
import stapel.auth.api.model.LogoutResponse
import stapel.auth.api.model.TokenPairResponse
import stapel.auth.model.OtpChannel
import stapel.auth.model.SignInKind
import stapel.auth.presentation.AuthEffect
import stapel.auth.presentation.OtpSignInIntent
import stapel.auth.presentation.OtpSignInPresenter
import stapel.auth.presentation.OtpSignInState
import stapel.auth.session.AuthState
import stapel.auth.session.AuthTokenRefresher
import stapel.auth.session.LogoutResult
import stapel.auth.session.SessionChange
import stapel.auth.session.SignOutReason
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.mvi.PresenterContext
import stapel.mvi.record
import stapel.network.SessionMode
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.runtime.DeviceOnlyStore
import stapel.session.CookieStatus
import stapel.session.Erasure
import stapel.session.SessionConfig
import stapel.session.SessionDependencies
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.ApiTransport
import stapel.wire.CallAccount
import stapel.wire.OperationCall
import stapel.wire.OperationSpec
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val STATUS = "jwt_status"
private const val ALREADY = "error.409.already_signed_in"
private val DOWN = FakeAnswer.Failure(TransportFailure.Offline("down"))
private val NOBODY = FakeAnswer.Value(JWTStatus(authenticated = false, message = "No tokens found"))

/** The library over the browser's cookies: the real refresher and session manager on a scripted transport. */
@OptIn(ExperimentalCoroutinesApi::class)
class CookieAuthTest {
    private class Web(scope: TestScope, config: AuthConfig = AuthConfig(), marks: DeviceOnlyStore? = null) {
        val clock = scope.virtualTimeClock()
        val transport = FakeApiTransport()
        val api = AuthApiClient(transport)
        val sessions = SessionManager(
            SessionDependencies(InMemoryTokenVault(), scope.backgroundScope, clock, signOutMarks = marks),
            AuthTokenRefresher(api),
            SessionConfig(mode = SessionMode.HttpOnlyCookies),
        )
        val auth = StapelAuth(
            api, sessions, StapelCache(StapelCacheConfig(json = WireJson, scope = scope.backgroundScope, clock = clock)),
            scope.backgroundScope, config, clock = clock,
        )
        val context = PresenterContext(scope.backgroundScope)

        init {
            transport.on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities()) }
            transport.on(STATUS) { NOBODY }
            transport.on(Ops.REFRESH) { refusal("error.401.refresh_not_provided", 401) }
            transport.on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
        }

        fun cookiesOf(id: String) {
            transport.on(STATUS) { live(id, access = true) }
            transport.on(Ops.REFRESH) { FakeAnswer.Value(TokenPairResponse(refresh = "r-$id", access = jwt(id))) }
            transport.on(Ops.ME) { FakeAnswer.Value(user(id)) }
        }

        fun live(id: String, access: Boolean) = FakeAnswer.Value(
            JWTStatus(
                authenticated = true,
                profile = JsonObject(mapOf("id" to JsonPrimitive(id))),
                tokens = JWTStatusTokens(access, !access, if (access) 1_900_000_000 else null, null),
            ),
        )

        fun calls(operationId: String): Int = transport.calls.count { it.first == operationId }
    }

    @Test
    fun theStatusEndpointIsReadAsAVerdictOrAsNone() = runTest {
        val w = Web(this)
        val refresher = AuthTokenRefresher(w.api)
        assertEquals<CookieStatus>(CookieStatus.SignedOut, refresher.cookieStatus())
        w.transport.on(STATUS) { w.live("u1", access = true) }
        assertEquals<CookieStatus>(
            CookieStatus.Live("u1", SessionKind.Authenticated, accessValid = true, accessExpiresAt = Instant.fromEpochSeconds(1_900_000_000)),
            refresher.cookieStatus(),
        )
        // A revoked pair: the tokens still verify, nobody is authenticated.
        w.transport.on(STATUS) { FakeAnswer.Value(JWTStatus(false, null, JWTStatusTokens(true, true, 1_900_000_000, 1_900_000_000))) }
        assertEquals<CookieStatus>(CookieStatus.SignedOut, refresher.cookieStatus())
        for (answer in listOf(DOWN, refusal("error.500.internal", 500), refusal("error.429.rate_limit", 429))) {
            w.transport.on(STATUS) { answer }
            assertIs<CookieStatus.Unknown>(refresher.cookieStatus())
        }
    }

    /** 503 to a sign-out, or a line that is cut, and to its repeat after a reload: nobody is signed in, and it is made once the server can. */
    @Test
    fun aSignOutAnswered503IsFinishedByALaterLoad() = runTest {
        for (answer in listOf(refusal("error.503.unavailable", 503), FakeAnswer.Failure(TransportFailure.ConnectionFailed("cut off")))) finishedByALaterLoad(answer)
    }

    private suspend fun TestScope.finishedByALaterLoad(answer: FakeAnswer) {
        val marks = mutableMapOf<String, String>()
        val store = object : DeviceOnlyStore {
            override suspend fun read(key: String): String? = marks[key]

            override suspend fun write(key: String, value: String?) {
                if (value == null) marks -= key else marks[key] = value
            }
        }
        val w = Web(this, marks = store)
        w.cookiesOf("u1")
        w.auth.session.restore()
        runCurrent()
        w.transport.on(Ops.LOGOUT) { answer }
        assertEquals(LogoutResult.NotErased, w.auth.session.logout())

        val next = Web(this, marks = store)
        next.cookiesOf("u1")
        next.transport.on(Ops.LOGOUT) { answer }
        next.auth.session.restore()
        runCurrent()
        assertEquals<AuthState>(AuthState.Undetermined, next.auth.session.state.value)
        next.transport.on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
        advanceTimeBy(3.seconds)
        assertIs<AuthState.SignedOut>(next.auth.session.state.value)
        assertEquals(2, next.calls(Ops.LOGOUT))
        assertTrue(marks.isEmpty())
    }

    /** No answer to whose the cookies are ends the waiting: it is said, asked again a few times or for as long as it helps, and when the person asks. */
    @Test
    fun aStartWithoutAnAnswerIsNeverAWaitWithoutEnd() = runTest {
        for (status in listOf(429, 503, 403)) {
            val w = Web(this)
            w.transport.on(STATUS) { refusal("error.$status.x", status) }
            w.auth.session.restore()
            runCurrent()
            assertEquals<AuthState>(AuthState.Undetermined, w.auth.session.state.value, "$status")
            advanceTimeBy(30.minutes)
            assertEquals<AuthState>(AuthState.Undetermined, w.auth.session.state.value, "$status")
            if (status == 403) assertTrue(w.calls(STATUS) <= 6, "asked ${w.calls(STATUS)} times")
            w.cookiesOf("u1")
            assertEquals("u1", assertIs<AuthState.SignedIn>(w.auth.session.recheck(), "$status").accountId)
        }
    }

    /** Who is signed in is known without `me/`: the app opens, and only the name is missing until it is asked for again. */
    @Test
    fun aStartWithoutTheProfileOpensAllTheSame() = runTest {
        for (status in listOf(429, 503, 403)) {
            val w = Web(this)
            w.cookiesOf("u1")
            w.transport.on(Ops.ME) { refusal("error.$status.x", status) }
            w.auth.session.restore()
            runCurrent()
            assertEquals<AuthState>(AuthState.SignedIn(null, "u1"), w.auth.session.state.value, "$status")
            w.cookiesOf("u1")
            w.auth.session.recheck()
            runCurrent()
            assertEquals("u1", assertIs<AuthState.SignedIn>(w.auth.session.state.value, "$status").user?.id)
        }
    }

    @Test
    fun anUndeterminedStartIsNotSignedOutMintsNoGuestAndLoadsTheUserOnceFound() = runTest {
        val w = Web(this)
        w.transport.on(STATUS) { DOWN }
        w.auth.session.restore()
        runCurrent()
        assertEquals<AuthState>(AuthState.Undetermined, w.auth.session.state.value)
        assertIs<StapelResult.Err<*>>(w.auth.session.ensureGuest())
        assertEquals(0, w.calls(Ops.ANONYMOUS), "a guest would replace the member's cookies")
        w.cookiesOf("u1")
        advanceTimeBy(3.seconds)
        val state = assertIs<AuthState.SignedIn>(w.auth.session.state.value)
        assertEquals("u1", state.user?.id)
        assertEquals(1, w.calls(Ops.ME))
    }

    /**
     * The server will not renew this page's cookies: one question, the end with its reason, and nothing after it. Signed in
     * again and refused again, it is the same reason, never a wait or a question in between.
     */
    @Test
    fun aRefreshRefusedForItsOriginEndsEverySessionOnceWithTheSameReason() = runTest {
        val w = Web(this)
        w.auth.session.restore()
        runCurrent()
        val seen = mutableListOf<AuthState>()
        backgroundScope.launch { w.auth.session.state.collect { seen += it } }
        val kept = mutableListOf<Boolean>()
        w.sessions.registerLogoutHook { kept += w.sessions.keepsUnsent(it) }
        repeat(2) {
            w.cookiesOf("u1")
            w.sessions.adopt(TokenPair(jwt("u1"), "r-u1"), SessionKind.Authenticated)
            runCurrent()
            assertIs<AuthState.SignedIn>(w.auth.session.state.value)
            w.transport.on(STATUS) { NOBODY }
            w.transport.on(Ops.REFRESH) { refusal("error.403.refresh_origin_unproven", 403) }
            val before = w.calls(Ops.REFRESH)
            w.sessions.refresh()
            runCurrent()
            assertEquals<AuthState>(AuthState.SignedOut(SignOutReason.Expired), w.auth.session.state.value)
            advanceTimeBy(60.minutes)
            assertEquals(1, w.calls(Ops.REFRESH) - before)
            assertEquals<AuthState>(AuthState.SignedOut(SignOutReason.Expired), w.auth.session.state.value)
        }
        assertEquals(listOf(true, true), kept)
        assertTrue(seen.none { it == AuthState.Restoring || it == AuthState.Undetermined }, "$seen")
    }

    @Test
    fun aRefusalMeantForASignedInUserAdoptsTheSessionTheBrowserHolds() = runTest {
        for ((channel, op, code, status) in listOf(
            Refused(OtpChannel.Email, Ops.EMAIL_REQUEST, "error.409.email_taken", 409),
            Refused(OtpChannel.Email, Ops.EMAIL_REQUEST, "error.403.change_requires_current", 403),
            Refused(OtpChannel.Phone, Ops.PHONE_REQUEST, "error.409.phone_taken", 409),
        )) {
            val w = Web(this)
            w.auth.session.restore()
            w.transport.on(op) { refusal(code, status) }
            w.cookiesOf("u1")
            val p = OtpSignInPresenter(w.auth, w.context)
            val rec = p.record(backgroundScope)
            p.dispatch(OtpSignInIntent.RequestCode(channel, "a"))
            runCurrent()
            assertEquals("u1", assertIs<OtpSignInState.Done>(p.state.value, code).outcome.user.id)
            assertEquals(1, rec.effects.filterIsInstance<AuthEffect.SignedIn>().size)
            assertIs<AuthState.SignedIn>(w.auth.session.state.value)
        }
    }

    private data class Refused(val channel: OtpChannel, val op: String, val code: String, val status: Int)

    @Test
    fun theSameRefusalAtTheCodeStepAdoptsTheSessionToo() = runTest {
        val w = Web(this)
        w.auth.session.restore()
        w.transport.on(Ops.EMAIL_REQUEST) { FakeAnswer.Value(sent) }
        w.transport.on(Ops.EMAIL_VERIFY) { refusal("error.403.change_requires_current", 403) }
        val p = OtpSignInPresenter(w.auth, w.context)
        p.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Email, "a@example.com"))
        runCurrent()
        w.cookiesOf("u1")
        p.dispatch(OtpSignInIntent.SubmitCode("0000"))
        runCurrent()
        assertIs<OtpSignInState.Done>(p.state.value)
    }

    @Test
    fun withoutASessionTheRefusalIsShownAsTheServerSaidIt() = runTest {
        val w = Web(this)
        w.auth.session.restore()
        w.transport.on(Ops.EMAIL_REQUEST) { refusal("error.409.email_taken", 409) }
        val p = OtpSignInPresenter(w.auth, w.context)
        p.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Email, "a@example.com"))
        runCurrent()
        assertEquals("error.409.email_taken", assertIs<OtpSignInState.RequestFailed>(p.state.value).error.code.value)
        assertEquals<AuthState>(AuthState.SignedOut(null), w.auth.session.state.value)
    }

    private fun TestScope.refusedAsSignedIn(w: Web, onCodeStep: Boolean): OtpSignInPresenter {
        w.transport.on(Ops.EMAIL_REQUEST) { if (onCodeStep) FakeAnswer.Value(sent) else refusal(ALREADY, 409) }
        w.transport.on(Ops.EMAIL_VERIFY) { refusal(ALREADY, 409) }
        val p = OtpSignInPresenter(w.auth, w.context)
        p.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Email, "a@example.com"))
        runCurrent()
        if (onCodeStep) {
            p.dispatch(OtpSignInIntent.SubmitCode("0000"))
            runCurrent()
        }
        return p
    }

    @Test
    fun alreadySignedInSaysWhoAndContinuesOnlyWhenAsked() = runTest {
        for (onCodeStep in listOf(false, true)) {
            val w = Web(this)
            w.auth.session.restore()
            w.transport.on(Ops.ME) { FakeAnswer.Value(user("u1")) }
            val p = refusedAsSignedIn(w, onCodeStep)
            val rec = p.record(backgroundScope)
            val held = assertIs<OtpSignInState.AlreadySignedIn>(p.state.value, "on the code step: $onCodeStep")
            assertEquals("u1", held.user?.id)
            assertEquals<AuthState>(AuthState.SignedOut(null), w.auth.session.state.value, "nothing is adopted before the choice")

            w.cookiesOf("u1")
            p.dispatch(OtpSignInIntent.ContinueSignedIn)
            runCurrent()
            assertEquals("u1", assertIs<OtpSignInState.Done>(p.state.value).outcome.user.id)
            assertEquals(1, rec.effects.filterIsInstance<AuthEffect.SignedIn>().size)
            assertIs<AuthState.SignedIn>(w.auth.session.state.value)
        }
    }

    @Test
    fun alreadySignedInOffersSignOutAndReturnsToTheForm() = runTest {
        val w = Web(this)
        w.auth.session.restore()
        w.transport.on(Ops.ME) { refusal("error.401.unauthorized", 401) }
        val p = refusedAsSignedIn(w, onCodeStep = false)
        assertNull(assertIs<OtpSignInState.AlreadySignedIn>(p.state.value).user, "who is unknown when /me/ does not answer")
        p.dispatch(OtpSignInIntent.SignOut)
        runCurrent()
        assertEquals(1, w.calls(Ops.LOGOUT))
        assertEquals<OtpSignInState>(OtpSignInState.Idle(OtpChannel.Email, "a@example.com"), p.state.value)
    }

    /** u1 is signed in, another tab signed in as u3 while this tab's code was checked as u2's: the flow ends as u3's. */
    @Test
    fun aSignInOvertakenByAnotherTabEndsAsTheAccountOfTheCookies() = runTest {
        for (readable in listOf(true, false)) {
            val w = Web(this)
            w.cookiesOf("u1")
            w.auth.session.restore()
            runCurrent()
            w.transport.on(Ops.EMAIL_REQUEST) { FakeAnswer.Value(sent) }
            w.transport.on(Ops.EMAIL_VERIFY) {
                w.cookiesOf("u3")
                if (!readable) w.transport.on(Ops.ME) { DOWN }
                FakeAnswer.Value(session("u2", AuthResponseStatus.LoggedIn))
            }
            val changes = mutableListOf<SessionChange>()
            backgroundScope.launch { w.auth.session.changes.toList(changes) }
            val p = OtpSignInPresenter(w.auth, w.context)
            p.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Email, "a@example.com"))
            runCurrent()
            p.dispatch(OtpSignInIntent.SubmitCode("0000"))
            runCurrent()
            val state = assertIs<AuthState.SignedIn>(w.auth.session.state.value)
            assertEquals("u3", state.accountId)
            assertEquals(if (readable) "u3" else null, state.user?.id)
            if (readable) assertEquals("u3", assertIs<OtpSignInState.Done>(p.state.value).outcome.user.id)
            else assertIs<OtpSignInState.CodeSent>(p.state.value)
            assertEquals(listOf<SessionChange>(SessionChange.Switched("u1", "u3")), changes)
        }
    }

    /** The answer does not say which guest was merged, and the cookies may have been another's: g1's data goes to nobody. */
    @Test
    fun aMergeUnderCookiesIsAChangeOfPerson() = runTest {
        for (overtaken in listOf(false, true)) {
            val w = Web(this)
            w.auth.session.restore()
            w.auth.sessionImpl.adopt(session("g1", AuthResponseStatus.Registered, guest = true))
            runCurrent()
            w.transport.on(Ops.EMAIL_REQUEST) { FakeAnswer.Value(sent) }
            w.transport.on(Ops.EMAIL_VERIFY) {
                w.cookiesOf(if (overtaken) "u3" else "u2")
                FakeAnswer.Value(session("u2", AuthResponseStatus.Merged))
            }
            val changes = mutableListOf<SessionChange>()
            backgroundScope.launch { w.auth.session.changes.toList(changes) }
            val p = OtpSignInPresenter(w.auth, w.context)
            p.dispatch(OtpSignInIntent.RequestCode(OtpChannel.Email, "a@example.com"))
            runCurrent()
            p.dispatch(OtpSignInIntent.SubmitCode("0000"))
            runCurrent()
            if (overtaken) {
                assertEquals(listOf<SessionChange>(SessionChange.Switched("g1", "u3")), changes)
            } else {
                assertEquals(SessionChange.SignedOut("g1", SignOutReason.AccountChanged), changes.first())
                val next = assertIs<SessionChange.SignedIn>(changes.last())
                assertEquals("u2" to SignInKind.Merged, next.user.id to next.kind)
                assertEquals(2, changes.size, "$changes")
            }
        }
    }

    /** The app asks about what was not sent; the way out of "already signed in" is a sign-out like any other. */
    @Test
    fun signingOutOfTheHeldSessionAsksTheAppFirst() = runTest {
        val answers = mutableListOf(false, true)
        val w = Web(this, AuthConfig(confirmSignOut = { answers.removeAt(0) }))
        w.auth.session.restore()
        w.transport.on(Ops.ME) { FakeAnswer.Value(user("u1")) }
        val p = refusedAsSignedIn(w, onCodeStep = false)
        p.dispatch(OtpSignInIntent.SignOut)
        runCurrent()
        assertEquals(0, w.calls(Ops.LOGOUT), "signed out without asking the app")
        assertFalse(assertIs<OtpSignInState.AlreadySignedIn>(p.state.value).busy)
        p.dispatch(OtpSignInIntent.SignOut)
        runCurrent()
        assertEquals(1, w.calls(Ops.LOGOUT))
        assertIs<OtpSignInState.Idle>(p.state.value)
    }

    @Test
    fun continuingAfterTheSessionEndedReturnsToTheForm() = runTest {
        val w = Web(this)
        w.auth.session.restore()
        w.transport.on(Ops.ME) { refusal("error.401.unauthorized", 401) }
        val p = refusedAsSignedIn(w, onCodeStep = false)
        p.dispatch(OtpSignInIntent.ContinueSignedIn)
        runCurrent()
        assertEquals<OtpSignInState>(OtpSignInState.Idle(OtpChannel.Email, "a@example.com"), p.state.value)
    }

    private fun wire(body: Any?): String = when (body) {
        is EmailAuthRequest -> WireJson.encodeToString(EmailAuthRequest.serializer(), body)
        is EmailAuthVerify -> WireJson.encodeToString(EmailAuthVerify.serializer(), body)
        is PhoneAuthRequest -> WireJson.encodeToString(PhoneAuthRequest.serializer(), body)
        is PhoneAuthVerify -> WireJson.encodeToString(PhoneAuthVerify.serializer(), body)
        else -> error("not a one-time-code body: $body")
    }

    /** A sign-in is not a change of the current account's contact: neither call says it is. */
    @Test
    fun aSignInFormNeverAsksForTheCurrentAccount() = runTest {
        for ((channel, request, verify) in listOf(
            Triple(OtpChannel.Email, Ops.EMAIL_REQUEST, Ops.EMAIL_VERIFY),
            Triple(OtpChannel.Phone, Ops.PHONE_REQUEST, Ops.PHONE_VERIFY),
        )) {
            val w = Web(this)
            w.auth.session.restore()
            w.transport.on(request) { FakeAnswer.Value(sent) }
            w.transport.on(verify) { refusal("error.400.invalid_code", 400) }
            val p = OtpSignInPresenter(w.auth, w.context)
            p.dispatch(OtpSignInIntent.RequestCode(channel, "a"))
            runCurrent()
            p.dispatch(OtpSignInIntent.SubmitCode("0000"))
            runCurrent()
            for (op in listOf(request, verify)) {
                val body = Json.parseToJsonElement(wire(w.transport.calls.single { it.first == op }.second.body)) as JsonObject
                assertTrue(body.keys.any { it == "email" || it == "phone" }, "$op: $body")
                assertNull(body["for_current_account"], "$op: $body")
            }
        }
    }

    /** The cookies become another account's at each step of a's sign-out; that account stays signed in. */
    @Test
    fun aSignOutIsOfTheAccountThatAskedAndOfNoOther() = runTest {
        for (step in listOf("the renewal", "a farewell", "the server's answer")) {
            val w = Web(this)
            w.auth.session.restore()
            w.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
            runCurrent()
            val overtake: suspend () -> Unit = {
                w.cookiesOf("u2")
                w.sessions.adopt(TokenPair(jwt("u2"), "r-u2"), SessionKind.Authenticated)
            }
            val seen = mutableListOf<String?>()
            var farewells = 0
            w.sessions.registerFarewellHook {
                farewells++
                if (step == "a farewell") overtake()
            }
            val auth = StapelAuth(
                AuthApiClient(object : ApiTransport by w.transport {
                    override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
                        if (spec.id == Ops.LOGOUT) {
                            seen += currentCoroutineContext()[CallAccount]?.id
                            overtake()
                            return spec.errors.transport(TransportFailure.Unauthenticated(null)).let { StapelResult.Err(it) }
                        }
                        return w.transport.execute(spec, call)
                    }
                }),
                object : SessionManager by w.sessions {
                    override suspend fun accessToken(): String? {
                        if (step == "the renewal") overtake()
                        return w.sessions.accessToken()
                    }
                },
                StapelCache(StapelCacheConfig(json = WireJson, scope = backgroundScope, clock = w.clock)), backgroundScope, clock = w.clock,
            )
            assertEquals(LogoutResult.LocalOnly, auth.session.logout(), step)
            assertEquals(if (step == "the server's answer") listOf<String?>("u1") else emptyList(), seen, "$step: sent under u2's cookies")
            if (step == "the renewal") assertEquals(0, farewells, "u2's device was unregistered")
            assertEquals("u2", (w.sessions.state.value as? SessionState.Authenticated)?.accountId, step)
        }
    }

    /** A session nobody had named is named by the sign-out's own renewal: the server's sign-out is that account's. */
    @Test
    fun aSignOutIsOfTheAccountItsOwnRenewalNamed() = runTest {
        val w = Web(this)
        w.auth.session.restore()
        w.sessions.adopt(TokenPair("unnamed", "r", accessExpiresAt = w.clock.now() - 1.minutes), SessionKind.Authenticated)
        runCurrent()
        assertNull(assertIs<SessionState.Authenticated>(w.sessions.state.value).accountId)
        w.cookiesOf("u1")
        val seen = mutableListOf<String?>()
        val auth = StapelAuth(
            AuthApiClient(object : ApiTransport by w.transport {
                override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
                    if (spec.id == Ops.LOGOUT) seen += currentCoroutineContext()[CallAccount]?.id
                    return w.transport.execute(spec, call)
                }
            }),
            w.sessions, StapelCache(StapelCacheConfig(json = WireJson, scope = backgroundScope, clock = w.clock)), backgroundScope, clock = w.clock,
        )
        assertEquals(LogoutResult.RevokedOnServer, auth.session.logout())
        assertEquals(listOf<String?>("u1"), seen, "the call names nobody, and is refused once the session is u1's")
    }

    @Test
    fun signOutReachesTheServerWithoutALocalSessionAndIsRepeatedOnce() = runTest {
        val w = Web(this)
        w.auth.session.restore()
        assertEquals(LogoutResult.RevokedOnServer, w.auth.session.logout())
        assertEquals(1, w.calls(Ops.LOGOUT))
        assertNull(w.transport.calls.last { it.first == Ops.LOGOUT }.second.body, "the cookies carry the session")

        w.transport.on(Ops.LOGOUT) { DOWN }
        assertEquals(LogoutResult.LocalOnly, w.auth.session.logout())
        assertEquals(3, w.calls(Ops.LOGOUT), "one repeat")

        // The cookies stay in the browser, and this app has no store to note it in.
        w.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        assertEquals(LogoutResult.MayReturn, w.auth.session.logout())
        runCurrent()
        assertEquals<AuthState>(AuthState.SignedOut(SignOutReason.UserRequested, Erasure.Failed), w.auth.session.state.value, "signed out whatever the server said")
    }

    @Test
    fun anotherAccountInTheCookiesReplacesTheOldOneAndNothingOfItStaysReachable() = runTest {
        val w = Web(this)
        w.cookiesOf("old")
        w.auth.session.restore()
        runCurrent()
        assertEquals("old", assertIs<AuthState.SignedIn>(w.auth.session.state.value).user?.id)
        val states = mutableListOf<AuthState>()
        val changes = mutableListOf<SessionChange>()
        backgroundScope.launch { w.auth.session.state.toList(states) }
        backgroundScope.launch { w.auth.session.changes.toList(changes) }
        runCurrent()

        w.cookiesOf("new")
        w.transport.on(Ops.ME) { DOWN }
        w.auth.session.recheck()
        runCurrent()
        val switched = assertIs<AuthState.SignedIn>(w.auth.session.state.value)
        assertEquals("new", switched.accountId)
        assertNull(switched.user, "the new profile could not be read, and the old one is gone")
        w.cookiesOf("new")
        w.auth.session.refreshUser()
        runCurrent()
        assertEquals("new", assertIs<AuthState.SignedIn>(w.auth.session.state.value).user?.id)

        assertEquals(
            listOf(SessionChange.SignedOut("old", SignOutReason.AccountChanged), SessionChange.Switched("old", "new")),
            changes,
        )
        for (s in states.filterIsInstance<AuthState.SignedIn>()) {
            assertTrue(s.user == null || s.user.id == s.accountId, "a state mixed two accounts: $s")
        }
    }

    @Test
    fun aProfileOfAnotherAccountIsNeverPublishedUnderTheCurrentOne() = runTest {
        val w = Web(this)
        w.cookiesOf("old")
        w.auth.session.restore()
        w.cookiesOf("new")
        w.auth.session.refreshUser()
        advanceTimeBy(1.minutes)
        val state = assertIs<AuthState.SignedIn>(w.auth.session.state.value)
        assertEquals("new", state.accountId)
        assertEquals("new", state.user?.id)
    }
}
