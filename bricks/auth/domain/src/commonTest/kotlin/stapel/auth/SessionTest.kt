package stapel.auth

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.auth.api.AuthApiClient
import stapel.auth.api.model.AnonymousAuth
import stapel.auth.api.model.AuthResponseStatus
import stapel.auth.api.model.LogoutRequest
import stapel.auth.api.model.LogoutResponse
import stapel.auth.api.model.TokenPairResponse
import stapel.auth.error.AuthError
import stapel.auth.error.AuthErrorReason
import stapel.auth.session.AuthState
import stapel.auth.session.AuthTokenRefresher
import stapel.auth.session.LogoutResult
import stapel.auth.session.SessionChange
import stapel.auth.session.SignOutReason
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.session.RefreshOutcome
import stapel.session.Erasure
import stapel.session.SessionEnd
import stapel.session.SignInIdentifier
import stapel.session.SessionKind
import stapel.session.TokenPair
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.StoredSession
import stapel.session.vault.TokenVault
import stapel.session.vault.VaultRead
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SessionTest {
    private suspend fun refresherAnswering(answer: FakeAnswer): RefreshOutcome {
        val transport = FakeApiTransport().apply { on(Ops.REFRESH) { answer } }
        return AuthTokenRefresher(AuthApiClient(transport)).refresh(TokenPair("a", "r"))
    }

    @Test
    fun refreshCodesMapToSessionEnds() = runTest {
        val table = mapOf(
            "error.401.refresh_revoked" to SessionEnd.Revoked,
            "error.401.token_revoked" to SessionEnd.Revoked,
            "error.401.refresh_invalid" to SessionEnd.Expired,
            "error.401.refresh_not_provided" to SessionEnd.Expired,
            "error.401.account_disabled" to SessionEnd.AccountDisabled,
            "error.401.user_not_found" to SessionEnd.Unknown,
            "error.401.something_new" to SessionEnd.Unknown,
        )
        for ((code, end) in table) {
            // The pipeline classifies every 401 as a transport `Unauthenticated` carrying the envelope.
            val envelope = ErrorEnvelope(ErrorCode(code), 401, ErrorParams.Empty)
            val outcome = refresherAnswering(FakeAnswer.Failure(TransportFailure.Unauthenticated(envelope)))
            assertEquals(RefreshOutcome.Rejected(end, code), outcome, code)
            // Also as a domain refusal (a contract that binds the code to the operation).
            assertEquals(RefreshOutcome.Rejected(end, code), refresherAnswering(refusal(code, 401)), "$code as domain")
        }
    }

    @Test
    fun anUnmeasuredRefreshIsTransientNeverAnEnd() = runTest {
        val transient = listOf(
            FakeAnswer.Failure(TransportFailure.Offline("down")),
            FakeAnswer.Failure(TransportFailure.ServerFault(ErrorEnvelope(ErrorCode("stapel.http.500"), 500, ErrorParams.Empty))),
            FakeAnswer.Failure(TransportFailure.RateLimited(null, ErrorEnvelope(ErrorCode("error.429.rate_limit"), 429, ErrorParams.Empty))),
            refusal("error.400.bad_request", 400),
            refusal("error.403.forbidden", 403),
            refusal("error.403.csrf_failed", 403),
            FakeAnswer.Failure(TransportFailure.ContractViolation("refresh", "unreadable", 200)),
        )
        for (answer in transient) assertIs<RefreshOutcome.Transient>(refresherAnswering(answer))
        // Only a refresh that reached no server carries no answer; every answered one carries the server's.
        val answers = transient.map { (refresherAnswering(it) as RefreshOutcome.Transient).answer?.status }
        assertEquals(listOf(null, 500, 429, 400, 403, 403, null), answers)
        // What a cookie start gives up on after a few tries.
        val repeatable = transient.map { (refresherAnswering(it) as RefreshOutcome.Transient).repeatable }
        assertEquals(listOf(true, true, true, false, false, false, false), repeatable)
    }

    @Test
    fun rotationReturnsBothNewTokens() = runTest {
        val outcome = refresherAnswering(FakeAnswer.Value(TokenPairResponse(refresh = "r2", access = "a2")))
        assertEquals(RefreshOutcome.Rotated(TokenPair("a2", "r2")), outcome)
    }

    @Test
    fun guestPromotedInPlaceKeepsTheIdAndMergeReportsBothIds() = runTest {
        val f = Fixture(this).start()
        val changes = mutableListOf<SessionChange>()
        backgroundScope.launch { f.auth.session.changes.toList(changes) }
        runCurrent()
        f.transport.on(Ops.ANONYMOUS) { FakeAnswer.Value(session("guest-1", AuthResponseStatus.Registered, guest = true)) }
        val guest = (f.auth.session.ensureGuest() as StapelResult.Ok).value
        runCurrent()
        assertTrue(guest.isGuest)
        assertIs<AuthState.Guest>(f.auth.session.state.value)

        // Promotion: same id, no longer a guest.
        f.auth.sessionImpl.adopt(session("guest-1", AuthResponseStatus.Registered, salt = "p"))
        runCurrent()
        assertEquals(SessionChange.Promoted::class, changes.last()::class)
        assertIs<AuthState.SignedIn>(f.auth.session.state.value)

        // A second guest merged into an existing account: the id changes.
        f.sessions.logout()
        runCurrent()
        f.transport.on(Ops.ANONYMOUS) { FakeAnswer.Value(session("guest-2", AuthResponseStatus.Registered, guest = true)) }
        f.auth.session.ensureGuest()
        f.auth.sessionImpl.adopt(session("acct-9", AuthResponseStatus.Merged))
        runCurrent()
        val merged = changes.last()
        assertIs<SessionChange.Merged>(merged)
        assertEquals("guest-2", merged.fromGuestId)
        assertEquals("acct-9", merged.into.id)
    }

    /** A host asks for a guest at every start: the member whose sign-in cannot be read now keeps it. */
    @Test
    fun noGuestTakesThePlaceOfASignInThatCannotBeRead() = runTest {
        var locked = true
        val vault = object : TokenVault by InMemoryTokenVault() {
            var record = StoredSession(TokenPair(jwt("u1"), "r-u1"), SessionKind.Authenticated)

            override suspend fun read(): VaultRead = if (locked) VaultRead.Unreadable("locked") else VaultRead.Present(record)

            override suspend fun write(session: StoredSession) {
                record = session
            }
        }
        val f = Fixture(this, vault = vault).start()
        f.transport.on(Ops.ANONYMOUS) { FakeAnswer.Value(session("guest-1", AuthResponseStatus.Registered, guest = true)) }
        f.transport.on(Ops.ME) { FakeAnswer.Value(user("u1")) }
        assertIs<StapelResult.Err<*>>(f.auth.session.ensureGuest())
        assertEquals(0, f.calls(Ops.ANONYMOUS))
        assertEquals("r-u1", vault.record.tokens.refreshToken)
        locked = false
        assertEquals("u1", (f.auth.session.ensureGuest() as StapelResult.Ok).value.id)
        assertEquals(0, f.calls(Ops.ANONYMOUS))
    }

    /** An app that knows guests only is never locked out: a lost record does not stop one, and a sign-out clears the rest away. */
    @Test
    fun aGuestBeginsOverALostRecordAndAfterASignOut() = runTest {
        for (lost in listOf(true, false)) {
            var held = true
            val vault = object : TokenVault by InMemoryTokenVault() {
                override suspend fun read(): VaultRead = if (held) VaultRead.Unreadable("damaged", lost) else VaultRead.Empty

                override suspend fun clear() {
                    held = false
                }
            }
            val f = Fixture(this, vault = vault).start()
            f.transport.on(Ops.ANONYMOUS) { FakeAnswer.Value(session("guest-1", AuthResponseStatus.Registered, guest = true)) }
            val left = if (lost) Erasure.Done else Erasure.Unknown
            runCurrent()
            assertEquals<AuthState>(AuthState.SignedOut(SignOutReason.StorageLost, left), f.auth.session.state.value)
            if (!lost) {
                assertIs<StapelResult.Err<*>>(f.auth.session.ensureGuest())
                assertEquals(LogoutResult.LocalOnly, f.auth.session.logout())
            }
            assertEquals("guest-1", (f.auth.session.ensureGuest() as StapelResult.Ok).value.id)
        }
    }

    @Test
    fun anInstallationIdThatCannotBeReadKeepsNobodyFromSigningIn() = runTest {
        val f = Fixture(this, deviceId = { error("locked") }).start()
        f.transport.on(Ops.ANONYMOUS) { FakeAnswer.Value(session("guest-1", AuthResponseStatus.Registered, guest = true)) }
        assertIs<StapelResult.Ok<*>>(f.auth.session.ensureGuest())
        assertEquals(null, (f.bodies(Ops.ANONYMOUS).single() as AnonymousAuth).deviceId)
        assertNull(f.auth.deviceIdSource(), "the code request reads the id through the same source")
    }

    @Test
    fun signInWithoutAPriorGuestIsAPlainSignIn() = runTest {
        val f = Fixture(this).start()
        val changes = mutableListOf<SessionChange>()
        backgroundScope.launch { f.auth.session.changes.toList(changes) }
        runCurrent()
        f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        runCurrent()
        assertIs<SessionChange.SignedIn>(changes.single())
    }

    @Test
    fun whatAnAccountSignsInWithIsAskedAsThatAccountAndNamedForNoOther() = runTest {
        val f = Fixture(this).start()
        f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        f.transport.on(Ops.ME) { FakeAnswer.Value(user("u1", email = "new@example.com")) }
        suspend fun of(account: String) = f.auth.sessionImpl.identifiersOf(account)
        fun names(email: String) = StapelResult.Ok(setOf(SignInIdentifier(SignInIdentifier.Kind.Email, email), SignInIdentifier(SignInIdentifier.Kind.Username, "u-u1")))
        assertEquals<Any>(names("new@example.com"), of("u1"), "a contact changed elsewhere")
        assertIs<StapelResult.Err<*>>(of("u2"))
        f.transport.on(Ops.ME) { FakeAnswer.Failure(TransportFailure.Offline("down")) }
        assertEquals<Any>(names("a@example.com"), of("u1"), "what is known here")
        assertIs<StapelResult.Err<*>>(of("u2"))
    }

    @Test
    fun logoutSendsTheCurrentRefreshTokenAndAlwaysClearsLocally() = runTest {
        val f = Fixture(this).start()
        f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        f.transport.on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
        assertEquals(LogoutResult.RevokedOnServer, f.auth.session.logout())
        assertEquals(LogoutRequest("r-u1-"), f.bodies(Ops.LOGOUT).single())
        runCurrent()
        assertEquals(AuthState.SignedOut(SignOutReason.UserRequested), f.auth.session.state.value)
        assertNull(f.sessions.currentTokens())

        // Server refuses (or is unreachable): still signed out locally, reported as LocalOnly.
        f.auth.sessionImpl.adopt(session("u2", AuthResponseStatus.LoggedIn))
        f.transport.on(Ops.LOGOUT) { FakeAnswer.Failure(TransportFailure.Offline("down")) }
        assertEquals(LogoutResult.LocalOnly, f.auth.session.logout())
        assertNull(f.sessions.currentTokens())
    }

    @Test
    fun farewellHooksRunWithTheBearerValidBeforeTheServerRevokeAndNeverBlockSignOut() = runTest {
        val f = Fixture(this).start()
        f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        f.transport.on(Ops.LOGOUT) { FakeAnswer.Value(LogoutResponse("ok")) }
        val seen = mutableListOf<String>()
        f.sessions.registerFarewellHook {
            // What a hook's authenticated call would carry, and whether the revoke already went out.
            seen += "token=${f.sessions.currentTokens()?.accessToken != null} logoutCalls=${f.calls(Ops.LOGOUT)}"
        }
        f.sessions.registerFarewellHook { throw IllegalStateException("a failing farewell") }
        f.sessions.registerFarewellHook { kotlinx.coroutines.awaitCancellation() }

        assertEquals(LogoutResult.RevokedOnServer, f.auth.session.logout())
        assertEquals(listOf("token=true logoutCalls=0"), seen)
        assertEquals(1, f.calls(Ops.LOGOUT), "the revoke still went out after a failing and a hanging hook")
        runCurrent()
        assertEquals(AuthState.SignedOut(SignOutReason.UserRequested), f.auth.session.state.value)
        assertNull(f.sessions.currentTokens())
    }

    @Test
    fun aRejectedRefreshSignsOutWithTheMappedReason() = runTest {
        val f = Fixture(this, refresher = { RefreshOutcome.Rejected(SessionEnd.Revoked, "error.401.refresh_revoked") }).start()
        f.auth.sessionImpl.adopt(session("u1", AuthResponseStatus.LoggedIn))
        val changes = mutableListOf<SessionChange>()
        backgroundScope.launch { f.auth.session.changes.toList(changes) }
        runCurrent()
        f.sessions.refresh(null)
        runCurrent()
        assertEquals(AuthState.SignedOut(SignOutReason.Revoked), f.auth.session.state.value)
        assertEquals(SessionChange.SignedOut("u1", SignOutReason.Revoked), changes.single())
    }

    @Test
    fun errorsAreClassifiedByCode() {
        fun reason(code: String, status: Int, params: Map<String, String> = emptyMap()) =
            AuthError.of(stapel.result.ServerRefusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(params)))).reason
        assertEquals(AuthErrorReason.InvalidCode, reason("error.400.invalid_code_attempts", 400))
        assertEquals(AuthErrorReason.Blocked, reason("error.422.blocked", 422))
        assertEquals(AuthErrorReason.AccountLocked, reason("error.423.account_locked", 423))
        assertEquals(AuthErrorReason.RateLimited, reason("error.429.rate_limit", 429))
        assertEquals(AuthErrorReason.InvalidCredentials, reason("error.401.invalid_credentials", 401))
        assertEquals(AuthErrorReason.CaptchaRequired, reason("error.400.captcha_required", 400))
        assertEquals(AuthErrorReason.CaptchaInvalid, reason("error.400.captcha_invalid", 400))
        assertEquals(AuthErrorReason.AlreadyTaken, reason("error.409.email_taken", 409))
        assertEquals(AuthErrorReason.InvalidInput, reason("error.400.field.required", 400))
        val attempts = AuthError.of(stapel.result.ServerRefusal(ErrorEnvelope(ErrorCode("error.400.invalid_code_attempts"), 400, ErrorParams(mapOf("attempts_remaining" to "3")))))
        assertEquals(3, attempts.attemptsRemaining)
        assertEquals(AuthErrorReason.Network, AuthError.of(TransportFailure.Offline("x")).reason)
    }
}
