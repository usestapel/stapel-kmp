package stapel.auth.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.auth.api.AuthApi
import stapel.auth.api.model.AnonymousAuth
import stapel.auth.api.model.AuthResponse
import stapel.auth.api.model.LogoutRequest
import stapel.auth.error.AuthError
import stapel.auth.error.AuthErrorReason
import stapel.auth.internal.LoginStep
import stapel.auth.internal.kind
import stapel.auth.internal.removedCredential
import stapel.auth.internal.toDomain
import stapel.auth.internal.toStep
import stapel.auth.model.AuthUser
import stapel.auth.model.SignInKind
import stapel.auth.model.SignInOutcome
import stapel.network.SessionMode
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.session.Erasure
import stapel.session.SessionEnd
import stapel.session.SessionEvent
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.SignInIdentifier
import stapel.session.TokenPair
import stapel.wire.CallAccount
import stapel.wire.sameAccount
import kotlin.concurrent.Volatile
import kotlin.coroutines.ContinuationInterceptor
import kotlin.io.encoding.Base64
import kotlin.time.Clock

/** Result of turning a login answer into a session (or a challenge). */
internal sealed interface Completion {
    data class Done(val outcome: SignInOutcome) : Completion

    data class Refused(val error: AuthError) : Completion
}

/**
 * [AuthSession] over a [SessionManager]. The only place in the library that writes tokens: every
 * session-minting answer goes through [complete] / [adopt].
 */
internal class DefaultAuthSession(
    private val api: AuthApi,
    private val sessions: SessionManager,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val deviceId: suspend () -> String?,
    private val notices: PendingNotices,
) : AuthSession {
    private val user = MutableStateFlow<AuthUser?>(null)
    private val changeFlow = MutableSharedFlow<SessionChange>(extraBufferCapacity = 64)
    private val adoptLock = Mutex()
    private val userLock = Mutex()
    private var actingUserId: String? = null

    /** The account of the last sign-in made here, and whether it is still being adopted. */
    @Volatile
    private var signedInId: String? = null

    @Volatile
    private var adopting = false

    /** The member or guest a sign-in made here replaces; whose end it is when that sign-in fails and nobody follows. */
    @Volatile
    private var replacing: String? = null
    private val cookies: Boolean get() = sessions.mode == SessionMode.HttpOnlyCookies

    override val changes: SharedFlow<SessionChange> = changeFlow.asSharedFlow()

    override val state: StateFlow<AuthState> = combine(sessions.state, user) { session, known ->
        when (session) {
            SessionState.Initializing -> AuthState.Restoring
            SessionState.Undetermined -> AuthState.Undetermined
            is SessionState.Authenticated -> AuthState.SignedIn(known?.takeIf { !it.isGuest && it.isOf(session) }, session.accountId)
            is SessionState.Anonymous -> AuthState.Guest(known?.takeIf { it.isGuest && it.isOf(session) }, session.accountId)
            is SessionState.Unauthenticated -> AuthState.SignedOut(session.cause?.toReason(), session.erasure)
        }
    }.stateIn(scope, SharingStarted.Eagerly, AuthState.Restoring)

    init {
        // Before the next account's session is published: its state never carries the previous account's user.
        sessions.registerLogoutHook { cause ->
            if (cause == SessionEnd.AccountChanged && !adopting) {
                user.value = null
                signedInId = null
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            sessions.events.collect { event ->
                if (event is SessionEvent.Ended) {
                    val ended = replacing?.takeIf { event.cause == SessionEnd.StorageLost } ?: actingUserId
                    // A sign-in adopted between the end and this handler owns the user now: keep it.
                    if (sessions.state.value is SessionState.Unauthenticated) {
                        actingUserId = null
                        user.value = null
                        notices.sessionEnded(ended, keep = event.cause == SessionEnd.AccountChanged)
                    }
                    changeFlow.emit(SessionChange.SignedOut(ended, event.cause.toReason()))
                }
                // A sign-in made here says so itself ([adopt]).
                if (event is SessionEvent.AccountSwitched && !(event.signedInHere && sameAccount(signedInId, event.accountId))) {
                    notices.accountSwitched()
                    changeFlow.emit(SessionChange.Switched(event.previousAccountId, event.accountId))
                    scope.launch { currentUser() }
                }
                if (event is SessionEvent.Discovered) scope.launch { currentUser() }
            }
        }
    }

    override suspend fun restore() {
        sessions.restore()
        val current = sessions.awaitReady()
        if (current is SessionState.Authenticated || current is SessionState.Anonymous) {
            actingUserId = current.accountId() ?: sessions.currentTokens()?.let { userIdClaim(it.accessToken) }
            refreshUser()
        }
    }

    override suspend fun logout(): LogoutResult = sessions.awaitReady().let { asked -> finished { leaving(asked) { logout(asked) } } }

    /** Runs [signOut] to its end in the app's scope, also when whoever asked is gone: a screen left on the way. */
    private suspend fun <T> finished(signOut: suspend () -> T): T {
        if (!scope.isActive) return signOut()
        // What the caller is inside of stays known; its job and its dispatcher end with it.
        val context = currentCoroutineContext().minusKey(Job).minusKey(ContinuationInterceptor)
        return scope.async(context) { signOut() }.await()
    }

    /** Marks the session of [asked] as being signed out of, so that a refresh refused on the way does not end it as expired. */
    private suspend fun <T> leaving(asked: SessionState, block: suspend () -> T): T {
        val session = asked.generation() ?: return block()
        return sessions.signingOut(session, block)
    }

    /**
     * The sign-out of the account signed in now, once [confirmed]; null when it is not. Another account that takes over
     * while the person is asked stays signed in; when nobody was signed in and somebody is by now, the result is null too.
     */
    internal suspend fun signOut(everywhere: Boolean, confirmed: suspend () -> Boolean): SignOutEverywhereResult? {
        val asked = sessions.awaitReady()
        if (!confirmed()) return null
        if (!asked.isLive() && sessions.state.value.isLive()) return null
        return finished {
            leaving(asked) {
                if (everywhere) logoutEverywhere(asked) else SignOutEverywhereResult(othersRevoked = false, self = logout(asked))
            }
        }
    }

    /** Signs out of the session [asked] shows and of no other: under cookies another account may take over at any await. */
    private suspend fun logout(asked: SessionState): LogoutResult {
        val session = asked.generation()
        // Nobody was known when it was asked for: the call is about whatever cookies the browser holds.
        fun stands() = session == null || sessions.state.value.generation() == session
        fun overtaken() = session != null && sessions.state.value.generation().let { it != null && it != session }
        // Refresh first when the access token is past expiry, so the farewell calls and the logout
        // call are authenticated.
        sessions.accessToken()
        if (overtaken()) return LogoutResult.LocalOnly
        // Farewell hooks (push unregister, …) while the bearer is valid: the server logout below
        // blacklists the access token. Bounded by SessionConfig.farewellTimeout; failures are logged.
        sessions.farewell()
        // Read after the farewell: a hook's call may have rotated the pair. A cookie session holds no pair: the
        // call carries the refresh cookie and the answer clears the cookies, whether or not this app knew of them.
        val revoked = if (cookies) {
            stands() && revoke(asked, null) || stands() && revoke(asked, null)
        } else {
            val tokens = sessions.currentTokens()
            session != null && stands() && revoke(asked, tokens?.let { LogoutRequest(refreshToken = it.refreshToken) })
        }
        sessions.logout(session, revokeLater = !revoked)
        return when ((sessions.state.value as? SessionState.Unauthenticated)?.erasure) {
            Erasure.Pending -> LogoutResult.NotErased
            Erasure.Failed, Erasure.Unknown -> LogoutResult.MayReturn
            Erasure.Done, null -> if (revoked) LogoutResult.RevokedOnServer else LogoutResult.LocalOnly
        }
    }

    /** The server's sign-out, sent as the account of [asked] or not at all; the session may have learnt whose it is since. */
    private suspend fun revoke(asked: SessionState, body: LogoutRequest?): Boolean {
        if (!asked.isLive()) return api.logout(body) is StapelResult.Ok
        val account = asked.accountId() ?: sessions.state.value.takeIf { it.generation() == asked.generation() }?.accountId()
        return withContext(CallAccount(account)) { api.logout(body) } is StapelResult.Ok
    }

    override suspend fun logoutEverywhere(): SignOutEverywhereResult = sessions.awaitReady().let { asked -> finished { leaving(asked) { logoutEverywhere(asked) } } }

    private suspend fun logoutEverywhere(asked: SessionState): SignOutEverywhereResult {
        val others = asked.isLive() && withContext(CallAccount(asked.accountId())) { api.deleteSessions() } is StapelResult.Ok
        return SignOutEverywhereResult(othersRevoked = others, self = logout(asked))
    }

    override suspend fun refreshUser(): StapelResult<AuthUser, AuthError> = when (val me = api.getMe()) {
        is StapelResult.Ok -> {
            val mapped = me.value.toDomain()
            val current = sessions.state.value
            if (cookies && current.isLive() && current.accountId().let { it != null && !sameAccount(it, mapped.id) }) {
                // The cookies and this session name different accounts: the session follows the cookies.
                sessions.recheck()
            } else if (current.isLive()) {
                user.value = mapped
                actingUserId = mapped.id
            }
            StapelResult.Ok(mapped)
        }
        is StapelResult.Err -> StapelResult.Err(AuthError.of(me.error))
    }

    override suspend fun recheck(): AuthState {
        val current = sessions.recheck()
        if (current.isLive()) currentUser()
        return state.first { it.matches(sessions.state.value) }
    }

    /** The acting user, read from the server unless already known for the current account. */
    private suspend fun currentUser(): StapelResult<AuthUser, AuthError> = userLock.withLock {
        val account = sessions.state.value.accountId()
        user.value?.takeIf { account == null || it.id == account }?.let { StapelResult.Ok(it) } ?: refreshUser()
    }

    /**
     * What a first-factor request refused with [error] means when the browser may already hold a session: the
     * server reads the request as a signed-in user changing a contact. Asks whose session it is; null when there
     * is none (the refusal stands) or [error] is not such an answer.
     */
    internal suspend fun existingSession(error: StapelError): SignInOutcome.Session? {
        if (!cookies || error.code.value !in SIGNED_IN_REFUSALS) return null
        // A member this app already knows is changing a contact, and the refusal is about that.
        if (sessions.state.value is SessionState.Authenticated && user.value != null) return null
        return heldMember()
    }

    /** The member session already held (asked for again where the browser holds it), adopted; null when there is none. */
    internal suspend fun heldMember(): SignInOutcome.Session? {
        if (sessions.recheck() !is SessionState.Authenticated) return null
        val found = (currentUser() as? StapelResult.Ok)?.value ?: return null
        return SignInOutcome.Session(found, SignInKind.LoggedIn)
    }

    /**
     * Reads `me/` as whoever the browser's cookies are, over the transport without a session: no account is named, so nothing is
     * refused and no session changes hands. Set by `authModule()`; without it the session's own client is asked.
     */
    internal var whoseCookies: (suspend () -> AuthUser?)? = null

    /** Who is signed in, for showing only: nothing is adopted or published. Null when nobody can say. */
    internal suspend fun signedInUser(): AuthUser? =
        whoseCookies.takeIf { cookies }.let { if (it != null) it() else known() }

    private suspend fun known(): AuthUser? =
        user.value?.takeUnless { it.isGuest } ?: (api.getMe() as? StapelResult.Ok)?.value?.toDomain()

    /**
     * What [account] signs in with, asked as that account or not at all: the server's word first, since a contact
     * may have been changed elsewhere. An error when nobody can say.
     */
    internal suspend fun identifiersOf(account: String): StapelResult<Set<SignInIdentifier>, StapelError> {
        val asked = withContext(CallAccount(account)) { api.getMe() }
        val me = (asked as? StapelResult.Ok)?.value?.toDomain() ?: user.value
        if (me == null || !sameAccount(me.id, account)) return StapelResult.Err((asked as? StapelResult.Err)?.error ?: TransportFailure.Unauthenticated())
        val names = listOf(SignInIdentifier.Kind.Email to me.email, SignInIdentifier.Kind.Phone to me.phone, SignInIdentifier.Kind.Username to me.username)
        return StapelResult.Ok(names.mapNotNull { (kind, name) -> name?.takeIf(String::isNotBlank)?.let { SignInIdentifier(kind, it) } }.toSet())
    }

    /** Somebody may be signed in: no server, or no storage, has said so or denied it. A guest's pair would replace theirs. */
    private fun SessionState.unsaid() =
        this == SessionState.Undetermined || (this as? SessionState.Unauthenticated)?.erasure == Erasure.Unknown

    override suspend fun ensureGuest(): StapelResult<AuthUser, AuthError> {
        val settled = sessions.awaitReady()
        val current = if (settled.unsaid()) sessions.recheck() else settled
        if (current.unsaid()) return StapelResult.Err(AuthError.of(TransportFailure.ConnectionFailed("the session is undetermined")))
        if (current is SessionState.Authenticated || current is SessionState.Anonymous) {
            return user.value?.let { StapelResult.Ok(it) } ?: refreshUser()
        }
        return sessions.signingIn {
            when (val minted = api.anonymous(AnonymousAuth(deviceId = deviceId()))) {
                is StapelResult.Ok -> when (val adopted = adopt(minted.value)) {
                    is StapelResult.Ok -> StapelResult.Ok(adopted.value.user)
                    is StapelResult.Err -> adopted
                }
                is StapelResult.Err -> StapelResult.Err(AuthError.of(minted.error))
            }
        }
    }

    /**
     * [request], which signs somebody in, and what [finish] makes of its answer and of the session that asked: no refresh of the
     * session before it in between.
     */
    internal suspend fun <A, E : StapelError> signingIn(
        request: suspend () -> StapelResult<A, E>,
        finish: suspend (A, SessionState) -> Completion,
    ): StapelResult<Completion, E> = sessions.signingIn {
        val asked = sessions.state.value
        when (val answer = request()) {
            is StapelResult.Ok -> StapelResult.Ok(finish(answer.value, asked))
            is StapelResult.Err -> answer
        }
    }

    /** Turns a login-union answer to a request of the session [asked] into a session (adopted) or a challenge. */
    internal suspend fun complete(answer: stapel.auth.api.model.LoginResponse, asked: SessionState): Completion =
        when (val step = answer.toStep(clock.now())) {
            is LoginStep.Session -> sessionOrRefusal(step.response, asked)
            is LoginStep.Totp -> Completion.Done(SignInOutcome.TotpRequired(step.challenge))
            is LoginStep.FirstLogin -> Completion.Done(SignInOutcome.FirstLoginRequired(step.requires, step.challenge))
            is LoginStep.Unknown -> Completion.Refused(AuthError(AuthErrorReason.Unsupported, null))
        }

    /** Turns a plain session answer (`AuthResponse`) to a request of the session [asked] into an adopted session. */
    internal suspend fun sessionOrRefusal(response: AuthResponse, asked: SessionState): Completion =
        if (response.kind() == SignInKind.Rejected) {
            Completion.Refused(AuthError(AuthErrorReason.Other, null))
        } else {
            when (val adopted = adopt(response, asked)) {
                is StapelResult.Ok -> Completion.Done(adopted.value)
                is StapelResult.Err -> Completion.Refused(adopted.error)
            }
        }

    /**
     * Persists the pair through the session manager, publishes the user and the identity change. When another tab's sign-in
     * turned out to own the browser's cookies, the outcome is that account's, or the reason its profile could not be read.
     * [asked] is the session the answer was given to: a merge the server reports is about that guest and no other.
     */
    internal suspend fun adopt(
        response: AuthResponse,
        asked: SessionState = sessions.state.value,
    ): StapelResult<SignInOutcome.Session, AuthError> = adoptLock.withLock {
        val before = sessions.state.value
        val wasGuest = before is SessionState.Anonymous
        // The session's own word first: the profile of an account the app or another tab switched to may not have been read.
        val previousId = before.accountId() ?: actingUserId ?: sessions.currentTokens()?.let { userIdClaim(it.accessToken) }
        val next = response.user.toDomain()
        val kind = response.kind()
        val removed = response.credentialsRemoved.orEmpty().map(::removedCredential).toSet()
        // Before the session is published: whoever reacts to the new session already sees what was removed.
        val released = response.contactReleasedFromAnotherAccount == true
        notices.signingIn(next.id, previousId, removed, released) {
            user.value = next
            actingUserId = next.id
            signedInId = next.id
            adopting = true
            replacing = previousId.takeIf { before.isLive() }
            try {
                sessions.adopt(
                    TokenPair(accessToken = response.tokens.access, refreshToken = response.tokens.refresh),
                    if (next.isGuest) SessionKind.Anonymous else SessionKind.Authenticated,
                )
            } finally {
                adopting = false
            }
        }
        if ((sessions.state.value as? SessionState.Unauthenticated)?.cause == SessionEnd.StorageLost) return@withLock notKept(next.id)
        replacing = null
        val acting = sessions.state.value.accountId()
        if (cookies && acting != null && !sameAccount(acting, next.id)) return@withLock overtaken(next.id, acting)
        // The former account's profile may have been answered while its session was ending.
        if (sessions.state.value.isLive() && (acting == null || sameAccount(acting, next.id))) {
            user.update { known -> known?.takeIf { sameAccount(it.id, next.id) } ?: next }
            actingUserId = next.id
        }
        val former = previousId?.takeUnless { sameAccount(it, next.id) }
        // The answer does not name the guest. A bearer is the asking guest's own; the browser's cookies may have been another
        // guest's when the request left, and a sign-in names no account the server could compare them with.
        val merged = kind == SignInKind.Merged && !next.isGuest && !cookies && before.isGuestOf(asked)
        if (before.isLive() && former != null && !merged) {
            changeFlow.emit(SessionChange.SignedOut(former, SignOutReason.AccountChanged))
        }
        val change = when {
            merged && former != null -> SessionChange.Merged(former, next)
            wasGuest && !next.isGuest && previousId != null && former == null -> SessionChange.Promoted(next)
            else -> SessionChange.SignedIn(next, kind)
        }
        changeFlow.emit(change)
        StapelResult.Ok(SignInOutcome.Session(next, kind, removed, released))
    }

    /**
     * The session's store refused the pair of the sign-in as [answered], and nobody is signed in: in a browser with bearer
     * tokens the host brings a `TokenVault` that keeps them. The end of a session it replaced is told by its own event.
     */
    private suspend fun notKept(answered: String): StapelResult<SignInOutcome.Session, AuthError> {
        signedInId = null
        actingUserId = null
        user.value = null
        // What the server removed stays removed: it is said at the next sign-in as this account.
        notices.sessionEnded(answered, keep = true)
        return StapelResult.Err(AuthError(AuthErrorReason.Unsupported, null))
    }

    /** The cookies are [acting]'s and not those of the sign-in as [answered]; the session's own event tells of the change. */
    private suspend fun overtaken(answered: String, acting: String): StapelResult<SignInOutcome.Session, AuthError> {
        signedInId = null
        actingUserId = acting
        user.update { known -> known?.takeUnless { sameAccount(it.id, answered) } }
        notices.accountSwitched()
        return when (val found = currentUser()) {
            is StapelResult.Ok -> StapelResult.Ok(SignInOutcome.Session(found.value, SignInKind.LoggedIn))
            is StapelResult.Err -> found
        }
    }
}

/**
 * What the server answers to a first-factor request that carries a member's session: the address belongs to another
 * account, or would replace a verified one.
 */
private val SIGNED_IN_REFUSALS = setOf("error.409.email_taken", "error.409.phone_taken", "error.403.change_requires_current")

/** Whether this is the image of [session] (the published state follows the session's a moment later). */
private fun AuthState.matches(session: SessionState): Boolean = when (session) {
    SessionState.Initializing -> this == AuthState.Restoring
    SessionState.Undetermined -> this == AuthState.Undetermined
    is SessionState.Authenticated -> this is AuthState.SignedIn && accountId == session.accountId
    is SessionState.Anonymous -> this is AuthState.Guest && accountId == session.accountId
    is SessionState.Unauthenticated -> this is AuthState.SignedOut
}

/** Whether this is the profile of [session]'s account, as far as the session names one. */
private fun AuthUser.isOf(session: SessionState): Boolean = session.accountId().let { it == null || sameAccount(it, id) }

private fun SessionState.isLive(): Boolean = this is SessionState.Authenticated || this is SessionState.Anonymous

/** Whether this is a guest's session, and the guest is the one [asked] itself names. */
private fun SessionState.isGuestOf(asked: SessionState): Boolean = this is SessionState.Anonymous && asked is SessionState.Anonymous &&
    asked.accountId != null && sameAccount(accountId, asked.accountId)

internal fun SessionState.generation(): Long? = when (this) {
    is SessionState.Authenticated -> generation
    is SessionState.Anonymous -> generation
    else -> null
}

internal fun SessionState.accountId(): String? = when (this) {
    is SessionState.Authenticated -> accountId
    is SessionState.Anonymous -> accountId
    else -> null
}

internal fun SessionEnd.toReason(): SignOutReason = when (this) {
    SessionEnd.Logout -> SignOutReason.UserRequested
    SessionEnd.Expired -> SignOutReason.Expired
    SessionEnd.Revoked -> SignOutReason.Revoked
    SessionEnd.AccountDisabled -> SignOutReason.AccountDisabled
    SessionEnd.StorageLost -> SignOutReason.StorageLost
    SessionEnd.AccountChanged -> SignOutReason.AccountChanged
    SessionEnd.OtherTab -> SignOutReason.OtherTab
    SessionEnd.Unknown -> SignOutReason.Other
}

/** The `user_id` claim of an access JWT, read without verification (identity bookkeeping only). */
internal fun userIdClaim(token: String): String? {
    val parts = token.split('.')
    if (parts.size != 3) return null
    return try {
        val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(parts[1]).decodeToString()
        val json = Json.parseToJsonElement(payload) as? JsonObject ?: return null
        (json["user_id"] as? JsonPrimitive)?.content ?: (json["sub"] as? JsonPrimitive)?.content
    } catch (_: IllegalArgumentException) {
        null
    }
}
