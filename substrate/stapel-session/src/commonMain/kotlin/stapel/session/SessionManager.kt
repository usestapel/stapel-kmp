package stapel.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCredential
import stapel.network.SessionMode
import stapel.runtime.AppLifecycle
import stapel.runtime.Connectivity
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.IdGenerator
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.runtime.StapelTelemetry
import stapel.runtime.randomIdGenerator
import stapel.session.vault.TokenVault
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The one owner of the session's tokens. Rules it keeps (each has a test):
 *
 * 1. Born [SessionState.Initializing]; [restore] settles it from the vault.
 * 2. Single-flight refresh: concurrent callers join one refresh call.
 * 3. Compare before rotating: a 401 for a token that is no longer current, in the same session, is
 *    answered with the current token, without a network call. A request is bound to the session
 *    ([SessionState.Authenticated.generation]) it started under: once that session is over (sign-out,
 *    or another sign-in) the answer is [RefreshVerdict.SessionEnded], never another account's token.
 * 4. Three outcomes: rotated → persist, then publish; rejected → teardown; transient → nothing
 *    changes (an unmeasured refresh never signs anybody out).
 * 4a. A refresh left without any answer is sent once more at once, with the same credential and for the same waiters: the
 *    server may have rotated it, and answers the old one only for a short while (10 s). Not when 8 s have passed since it
 *    began (before connecting), when the session is no longer the current one, or after an answer that could not be read
 *    ([RefreshOutcome.Transient.repeatable]); a second one without an answer is transient. Offline, the
 *    callers wait up to those 8 s for the network. A start that does not know the session yet
 *    has its own pauses (rule 11) and never does this.
 * 5. The rotated pair is in the vault before any waiter receives it; a rotation marker is written
 *    before the refresh call so a process killed mid-rotation is detected on the next start.
 * 6. Teardown: tokens dropped (new requests see no session at once) → vault cleared → every [LogoutHook],
 *    concurrently, one shared budget ([SessionConfig.logoutHookTimeout]; one throwing or hanging does not stop
 *    the rest or the sign-out) → state published → [SessionEvent.Ended]. The state therefore flips once the
 *    hooks are done or the budget ran out, never later. The next [adopt] waits for the teardown. During an explicit [logout], [sessionLost] is a no-op.
 * 6a. An explicit [logout] first runs the farewell hooks ([farewell]) while the tokens are still
 *    current, bounded by [SessionConfig.farewellTimeout]; a refresh rejected meanwhile does not end
 *    the session under another cause — the sign-out that follows ends it as [SessionEnd.Logout]. The same holds from
 *    the start of [signingOut], which covers the requests before and after the farewell.
 * 7. Proactive refresh on the request path when the access token expires within
 *    [SessionConfig.proactiveRefreshWindow], clamped to a quarter of the token's own lifetime
 *    (`exp − iat`) so a short-lived token is not refreshed before every request; skipped while
 *    offline. No timers.
 * 8. A vault that cannot be read now settles [SessionEnd.StorageLost] with [Erasure.Unknown] and is kept: nobody is known to have
 *    signed out, and the next start or [recheck] may read it. A sign-in replaces the record, [logout] deletes it. A record that can
 *    never be read ([stapel.session.vault.VaultRead.Unreadable.lost]) is deleted at once: [SessionEnd.StorageLost] with
 *    [Erasure.Done], and what its account had not sent is kept. Never a crash, never plaintext.
 * 9. One process owns the session: the vault is not safe for concurrent writers in several processes.
 * 10. [SessionConfig.mode] decides where the credential lives. [SessionMode.BearerTokens]: the pair is in
 *    the vault and [accessToken] answers the bearer. [SessionMode.HttpOnlyCookies] (the web): the backend's
 *    httpOnly cookies carry the session and the manager holds no token: [adopt] and a rotation read the
 *    account, kind and expiry from the pair the answer's body held and drop it; [accessToken] and
 *    [currentTokens] answer null, the authenticator's credential is [SessionCredential.Cookies] (its rotation
 *    count is rule 3's "current token"); [restore] asks the server per [SessionConfig.cookieProbe]
 *    (a definite "nobody" settles signed out quietly, without [SessionEvent.Ended]); rules 2–7 hold as
 *    above (rule 5's marker is the browser's: the cookie is stored before the answer reaches the app).
 * 11. A cookie probe without a verdict settles [SessionState.Undetermined] and is repeated after 2, 5, 15, 30 and
 *    then every 60 seconds, at once when the network returns or the app comes to the foreground. After 5 answers in a
 *    row that asking again cannot change ([RefreshOutcome.Transient.repeatable], [CookieStatus.Unknown.repeatable]) it is
 *    repeated only by [recheck] and, once each time, when the person comes back or the network does (rule 15). The state stays [SessionState.Undetermined]: nobody is signed out and nothing is deleted.
 * 12. A refused cookie refresh ends the session only when [TokenRefresher.cookieStatus] does not say that the
 *    access cookie is still valid; while it is, the session goes on without refreshing and is re-checked when
 *    that cookie expires. A start that finds the page may never renew ([RefreshOutcome.Rejected.unasked]) settles
 *    [SessionState.Unauthenticated] with the refusal's cause.
 * 13. A cookie answer that names another account ends this account's session ([SessionEnd.AccountChanged], the
 *    logout hooks included) and adopts the other one under a new generation. Every answer that names an account is
 *    compared (ids without regard to letter case): a refresh, the status call, [recheck], rule 15 and a write the
 *    server refused as another account's, which is sent once more when the answer is still this account.
 *    A request made in the ended session is not sent again and gets no answer of the new one; one already on the
 *    wire ends as the server saw it, and its answer finds the ended account's cache closed.
 * 14. A pair in [SessionDependencies.legacyVault] is deleted at the first cookie start with a verdict: unsent when
 *    a cookie session exists, else after its refresh token was sent once (the answer sets the cookies).
 * 15. With cookies, each time the person comes back to the app ([AppLifecycle.returns]: the tab shown or focused
 *    again) or the network is back, one status call asks whose the cookies are, at most one every [SessionConfig.returnProbePause]; an
 *    answer without a verdict changes nothing. A deferred write made meanwhile waits for the answer. Between the
 *    cookies changing and the next observation only a server that checks the expected account can tell.
 * 16. [adopt] over a live session of another account ends that one as rule 13 does, once: [SessionEnd.AccountChanged] to
 *    every [LogoutHook], a new generation, [SessionEvent.AccountSwitched]. No signed-out state comes between, and the new
 *    account is published only after the hooks and the [SessionStartHook]s. The vault goes from one pair to the other in one
 *    write, so a process that ends in between starts as the new account. The same account adopted again, or a pair that
 *    names no account, ends nothing. With cookies, when another account is the current one or the person was away since the
 *    last session ended, one status call (3 s at most) asks whose the cookies are first: if another tab's sign-in came
 *    last, its account is the session, not the one of the pair. A caller reads [state] for who that is.
 * 17. In a browser a bearer session exists only where the host chose it: [SessionConfig.mode] must be named, and the
 *    [TokenVault] must be the host's own, since the platform's refuses every write there. A vault that refuses the pair of an
 *    [adopt] in a browser fails it: nothing is kept in memory and the state is [SessionState.Unauthenticated] with
 *    [SessionEnd.StorageLost]. A live session it was made over ends too. On the other platforms such a session goes on in
 *    memory until the process ends, and so does a browser session whose refreshed pair the host's vault refuses.
 * 18. Who signed out does not come back by a restart. The first step of a sign-out ([signingOut], [farewell]) is a mark in
 *    [SessionDependencies.signOutMarks] that names the pair the vault holds; the last one, when the pair is deleted, takes the
 *    mark away. A start that finds a named pair signs nobody in and deletes it. When the store does not take the mark, the pair
 *    leaves the vault at that first step, owed as rule 19 says, and the sign-out goes on with the one in memory; called off, it is stored again. When any other end fails to clear the vault, the
 *    mark is written then. A pair stored by a later sign-in is not named, so no mark signs it out. What is left is in
 *    [SessionState.Unauthenticated.erasure]. Without a mark store, or when it fails together with the vault, that is
 *    [Erasure.Failed]: the next start may sign the person in again. With cookies the mark names the account, and
 *    [restore] repeats the server's sign-out before anybody is signed in; until a server answers the state is
 *    [SessionState.Undetermined].
 *    A mark that is there and cannot be read says nothing: nobody is signed in, nothing is deleted ([Erasure.Unknown]), and
 *    [recheck], the app's return to the front and the next start read it again.
 *    With cookies a refresh answered beside the sign-out would leave them live: [signingOut] and [farewell] wait up to 5 s for one on the wire, and
 *    when one is answered later the sign-out is marked and made once more.
 * 19. A sign-out the server did not hear of ([logout] with `revokeLater`; one that another account's sign-in overtook; the pair a
 *    start finds under its mark) is owed: before the vault is cleared its refresh token goes to [SessionDependencies.owedSignOuts],
 *    and [TokenRefresher.revoke] is told of it, one at a time, when the network is back, also by a later process. Up to five tries in a
 *    row, then again at the next start, sign-in, return to the app or of the network, and not before the time the server
 *    asked for, 5 minutes at most ([RevokeOutcome.NoAnswer]). Any other answer ends it, and so does the token's expiry, 30 days
 *    at most, once the server was asked; 60 days after the sign-out it is dropped in any case, asked or not. What is kept is no
 *    session and no pair: nothing can refresh it or sign in with it, and no log names it. No start and no sign-in waits for the
 *    server's answer. The account's next sign-in cancels it, another account's does not; where the debt or the sign-in names no account, they count as the same, so that no live session is ended. Where the
 *    storage refuses it, or there is none, it is repeated from the memory of this run, five times. With cookies only a start or [recheck] repeats it: a page
 *    that offers a sign-in must not have the new cookies cleared by the late answer of the old sign-out. It names the account it is
 *    of where that is known, so that a server that checks it ends nobody else's session.
 * 20. In a browser a sign-out reaches every tab ([SessionDependencies.otherTabs]) without the server: a tab whose session is of
 *    that account ends it as [SessionEnd.OtherTab], hooks included; one that slept does when it is shown again, also offline. A
 *    session that began after the sign-out is never ended by it. With [SessionMode.BearerTokens] the vault decides: where it still
 *    holds a pair that is not marked, the tabs do not share the sign-in (or it was made anew), and the session goes on.
 *    A sign-in makes the other tabs look: [recheck] with cookies; with bearer tokens they take the pair of a vault they share.
 * 21. With cookies the answer to a refresh sets them, whoever is signed in by then. So a sign-in ([signingIn]) waits up to 5 s
 *    for a refresh on the wire, and a refresh that comes up during it is held back until it ends, 10 s at most. When either
 *    runs out, the server is asked whose the cookies are after the late answer, until it says so, and the app follows them; also when
 *    a sign-in is cancelled after its block began. A server's sign-out that is still owed is never made beside a sign-in. One page only: a
 *    refresh of another tab is not waited for, rule 15 finds what it set.
 */
public interface SessionManager {
    /** Current state; starts at [SessionState.Initializing]. */
    public val state: StateFlow<SessionState>

    /** One-shot events. */
    public val events: SharedFlow<SessionEvent>

    /** Reads the vault and settles [SessionState.Initializing]. Idempotent; called once by the app at start. */
    public suspend fun restore()

    /** Where this session's credential lives. */
    public val mode: SessionMode get() = SessionMode.BearerTokens

    /**
     * Asks the server now whose session the browser's cookies carry, adopts what it finds and returns the
     * state: a session unknown to this manager starts, another account replaces the current one (rule 13), and
     * an answer without a verdict changes nothing. With [SessionMode.BearerTokens] no server is asked; only a vault or a
     * sign-out mark that could not be read at the start ([Erasure.Unknown]) is read again. May be called
     * while a deferred write is being sent (inside `deliver { }`).
     */
    public suspend fun recheck(): SessionState = awaitReady()

    /** Suspends until the state is no longer [SessionState.Initializing] (it may be [SessionState.Undetermined]). */
    public suspend fun awaitReady(): SessionState

    /**
     * Adopts a freshly issued pair (sign-in, guest, QR, deep link): persists, then publishes a new generation. A live session
     * of another account is ended first (rule 16). Not cancellable once it began. In a browser it can fail: the state is then
     * [SessionState.Unauthenticated] with [SessionEnd.StorageLost] (rule 17).
     */
    public suspend fun adopt(tokens: TokenPair, kind: SessionKind)

    /** The access token for the next request (refreshing first when it is about to expire), or null. */
    public suspend fun accessToken(): String?

    /** The current pair (for the logout call, which sends the refresh token), or null. */
    public suspend fun currentTokens(): TokenPair?

    /** Single-flight refresh after a 401 for [failedToken] (null = no specific token). */
    public suspend fun refresh(failedToken: String? = null): RefreshVerdict

    /**
     * Explicit sign-out: the farewell hooks unless [farewell] already ran for this session (rule
     * 6a), then local teardown (rule 6). The server-side revoke is the caller's, best effort, and
     * must read [currentTokens] before calling this. With cookies it also settles a state that had no
     * session ([SessionState.Undetermined]) as signed out.
     */
    public suspend fun logout()

    /**
     * [logout] of the session [generation] ([SessionState.Authenticated.generation]) only: when another session is
     * the current one by now, nothing happens to it. For a caller that waited between the person's tap and this call.
     * An implementation of your own whose account can change overrides it: by default it is [logout].
     */
    public suspend fun logout(generation: Long): Unit = logout()

    /**
     * [logout] of the session [generation], or, with null, of a browser whose cookies nobody has named yet. [revokeLater] says
     * the server's sign-out was tried and did not get through: it is repeated (rule 19), and cookies count as not erased.
     * An implementation of your own delegates it; by default nothing is repeated.
     */
    public suspend fun logout(generation: Long?, revokeLater: Boolean): Unit = if (generation == null) logout() else logout(generation)

    /**
     * Tells the server now of the sign-outs it has not heard of (rule 19), each once and [atMost] so long in all; not before the
     * time it asked to wait. [atMost] ends every wait for the network and the server, but cannot interrupt a call to the Keystore or the
     * Keychain that blocks its thread: this returns when that does. True when nothing is owed any more. It ends no session here, and need not be called: they are
     * repeated anyway. For what must not come before them, such as the next person's push registration. No sign-in and no start
     * waits for this. An implementation of your own that wraps another delegates it; by default nothing is owed.
     */
    public suspend fun settleOwedSignOuts(atMost: Duration = 3.seconds): Boolean = true

    /**
     * Runs [block], a request whose answer signs somebody in, up to and including its [adopt]. With cookies no refresh is on the
     * wire at the same time (rule 21), so the cookies of the sign-in are the last ones; otherwise it is just [block]. Calls may
     * be nested. When [block] fails or is cancelled, the session is what it was. An implementation of your own that wraps
     * another delegates it; by default nothing waits.
     */
    public suspend fun <T> signingIn(block: suspend () -> T): T = block()

    /**
     * Runs [block], a sign-out the person has decided on, for the session [generation]. From here on that session can only end
     * as one: a refresh rejected meanwhile ends it as [SessionEnd.Logout], and whatever ends it, [keepsUnsent] is false. When
     * it has ended already, or ends as another account's sign-in, and its unsent work was kept, that is given up too
     * ([LogoutHook.onUnsentDiscarded]), unless its account is signed in again. Call it before the first request of the
     * sign-out, not from a hook. When [block] returns or fails without ending the session, the session goes on as before. When
     * its caller is cancelled inside [block], the sign-out is not called off: the manager carries it through as [logout] with
     * `revokeLater`. A process that dies inside [block], or whose scope ends there, starts signed out (rule 18).
     *
     * An implementation of your own that wraps another manager delegates it; by default only [block] runs.
     */
    public suspend fun <T> signingOut(generation: Long, block: suspend () -> T): T = block()

    /**
     * Asked in a [LogoutHook]: whether what the ending account has not sent yet stays on the device for the account to sign in
     * again. The cache, the chat's outbox and its recordings follow it; a hook of yours that deletes unsent work should ask too.
     *
     * The library's manager says yes when another account took over ([SessionEnd.AccountChanged]), when the server refused the
     * refresh for a reason that is no sign-out ([RefreshOutcome.Rejected.unasked]) and, with
     * [SessionMode.BearerTokens], when a member's session expired, or, in a browser, ended as [SessionEnd.StorageLost]: the vault
     * refused the pair of a new sign-in as the same account (rule 17), or the host said so itself ([sessionLost]). Nobody signed
     * out in any of these. It says no for a
     * sign-out, for one under way ([signingOut]), for a guest's expiry (a guest cannot come back) and for every other end.
     * Under [SessionMode.HttpOnlyCookies] an expiry is a no too: a sign-out in another tab reaches this one as
     * [SessionEnd.Expired], and what the person chose to delete there must not come back.
     *
     * An implementation of your own that wraps another manager delegates it; by default an expiry deletes.
     */
    public fun keepsUnsent(cause: SessionEnd): Boolean = cause == SessionEnd.AccountChanged

    /**
     * Runs every [FarewellHook] now, concurrently, while the session's tokens are still valid; all
     * of them together get [SessionConfig.farewellTimeout], after which they are cancelled. A caller
     * that revokes the session on the server before [logout] calls this first, so the hooks'
     * authenticated calls are made with a live bearer. At most once per session: [logout] skips it
     * when it already ran. Does nothing without a session. It begins a sign-out: a process that dies after it starts signed
     * out (rule 18), so call it only when [logout] follows.
     */
    public suspend fun farewell()

    /** Registers [hook] for every later explicit sign-out; close the handle to unregister. */
    public fun registerFarewellHook(hook: FarewellHook): AutoCloseable

    /**
     * A module learned independently that the session is dead. Returns whether it ended the
     * session; false while an explicit logout runs or when there is no session.
     */
    public suspend fun sessionLost(cause: SessionEnd): Boolean

    /** Registers [hook] for every later session end; close the handle to unregister. */
    public fun registerLogoutHook(hook: LogoutHook): AutoCloseable

    /**
     * Registers [hook] to run before a session is published; close the handle to unregister. An implementation of your own
     * that wraps another manager delegates it; by default nothing is registered.
     */
    public fun registerStartHook(hook: SessionStartHook): AutoCloseable = AutoCloseable {}

    /** The adapter `stapel-network` consumes. */
    public val authenticator: RequestAuthenticator
}

/** Collaborators of a [SessionManager]. */
public class SessionDependencies(
    /** Where the record lives. */
    public val vault: TokenVault,
    /** Application scope: a refresh runs here so a cancelled caller does not cancel it for the others. */
    public val scope: CoroutineScope,
    /** Time source for expiry and the rotation marker. */
    public val clock: Clock,
    /** When present, proactive refresh is skipped while it reports offline. */
    public val connectivity: Connectivity? = null,
    /** Diagnostics; never receives token material. */
    public val logger: StapelLogger = NoopLogger,
    /** Session telemetry (`rotation_interrupted`, …). */
    public val telemetry: StapelTelemetry = StapelTelemetry.Noop,
    /** Whether a cookie session may exist ([SessionMode.HttpOnlyCookies], see [CookieProbe]). */
    public val hint: SessionHint = SessionHint.Absent,
    /** When present, a cookie session is asked about when the app is in front again (rules 11 and 15). */
    public val lifecycle: AppLifecycle? = null,
    /**
     * Where an earlier build of a cookie app kept a token pair: read and emptied by rule 14, never written.
     * Null when there was none (this library never stored a pair in a browser).
     */
    public val legacyVault: TokenVault? = null,
    /**
     * Where a sign-out is marked before the vault is cleared (rule 18): not the vault itself, not in a backup, and it must
     * outlive the process. [platformSignOutMarks] is the platform's. Null, the default: a sign-out whose vault fails to clear may
     * be undone by a restart, and says so ([Erasure.Failed]).
     */
    public val signOutMarks: DeviceOnlyStore? = null,
    /** How the tabs of one browser tell each other of a sign-out (rule 20). [platformOtherTabs] is the platform's. */
    public val otherTabs: OtherTabs? = null,
    /** The salts of rules 18 and 20. */
    public val ids: IdGenerator = randomIdGenerator(),
    /**
     * Where a sign-out the server has not heard of waits for the next start (rule 19): as safe as [vault] and apart from it.
     * [platformOwedSignOutVaults] is the platform's. Null, the default: it is repeated only while the process runs, and the log says so
     * once. Not used with cookies.
     */
    public val owedSignOuts: OwedSignOutVaults? = null,
)

/** Tunables. */
public data class SessionConfig(
    /**
     * Refresh before sending when the access token expires within this window; [Duration.ZERO]
     * disables. The effective window is at most [PROACTIVE_WINDOW_SHARE] of the token's lifetime
     * (`exp − iat`, when both claims are present): a 5-second token refreshes in its last 1.25 s,
     * not before every request; a 15-minute token keeps the full 30 s.
     */
    val proactiveRefreshWindow: Duration = 30.seconds,
    /**
     * A rotation marker younger than this on start means another process may still be persisting:
     * wait it out once and re-read. An older one means a process died between the server's rotation
     * and our write (the backend's grace for the superseded token is 10 s).
     */
    val rotationHandoffWindow: Duration = 3.seconds,
    /**
     * The budget all [FarewellHook]s share on an explicit sign-out; a hook still running after it is
     * cancelled and the sign-out goes on.
     */
    val farewellTimeout: Duration = 3.seconds,
    /**
     * The budget all [LogoutHook]s share when a session ends (they start together); a hook still running after
     * it is cancelled and the session end goes on. It bounds how long the session state stays signed in after
     * the tokens were dropped, and how long a request waiting for a rejected refresh's verdict is held.
     */
    val logoutHookTimeout: Duration = 3.seconds,
    /**
     * In a browser the default is cookies; bearer only by explicit choice (this mode + a [TokenVault] of your own).
     *
     * Where the credential lives; null = the platform's ([SessionMode.defaultFor], resolved by
     * `sessionModule()` from the environment's client platform; in a browser always [SessionMode.HttpOnlyCookies]). The
     * plain [SessionManager] factory reads null as [SessionMode.BearerTokens], and in a browser refuses it.
     */
    val mode: SessionMode? = null,
    /** When a cookie session looks for its cookies at start ([SessionMode.HttpOnlyCookies] only). */
    val cookieProbe: CookieProbe = CookieProbe.HintThenStatus,
    /**
     * The least time between two questions about the cookies that the person's returns to the app cause
     * ([SessionMode.HttpOnlyCookies] only, rule 15).
     */
    val returnProbePause: Duration = 2.seconds,
)

/**
 * Creates the session manager. Plain function: usable without a DI container.
 *
 * @throws IllegalArgumentException in a browser when [SessionConfig.mode] is null: a page never gets a bearer session
 *   nobody asked for.
 */
public fun SessionManager(
    deps: SessionDependencies,
    refresher: TokenRefresher,
    config: SessionConfig = SessionConfig(),
): SessionManager {
    require(config.mode != null || !inBrowser) { "SessionManager(...) needs a session mode here. $BROWSER_SESSION_CHOICES" }
    return DefaultSessionManager(deps, refresher, config)
}

/**
 * Largest share of an access token's lifetime the proactive window may cover: the token is used
 * for at least the first three quarters of its life, and the refresh still lands before expiry
 * with a margin proportional to the lifetime (the request that triggers it is not delayed by a
 * refresh on every call, which a window longer than the lifetime would cause).
 */
public const val PROACTIVE_WINDOW_SHARE: Double = 0.25

