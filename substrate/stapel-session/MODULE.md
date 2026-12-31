# stapel-session — module map

## Provides
- `SessionManager` (+ `SessionDependencies`, `SessionConfig`, factory `SessionManager(...)`),
  `SessionState`, `SessionEnd`, `SessionKind`, `SessionEvent`, `TokenPair`, `jwtExpiry`.
- `platformSignOutMarks`, `Erasure`, `RevokeOutcome` (rules 18 and 19, below).
- Seams: `TokenRefresher` → `RefreshOutcome.Rotated | Rejected | Transient` (implemented by the
  authenticating brick over the bare transport); `LogoutHook`; `SessionStartHook` (before a sign-in or an account change is published);
  `SignInIdentifiers` (what an account signs in with, for a library that must know it again without a session; bound by the
  authenticating brick).
- Vault: `TokenVault`, `StoredSession`, `VaultRead`, `TokenVaultConfig`, `InMemoryTokenVault`,
  `platformTokenVault(platform, dispatchers, config)`; `OwedSignOutVaults`, `platformOwedSignOutVaults(platform, dispatchers, config)`.
- `di.sessionModule(config, vault)`: `SessionManager`, `RequestAuthenticator`, `TokenVault`,
  `SessionScopeHandle`, `SessionSupport.Sessions` (needs a `TokenRefresher` binding: without one
  `stapelKoin` fails at start naming the sign-in brick or `noSessionsModule()`).

## Invariants (each has a test; see the KDoc of `SessionManager` for the list)
Born `Initializing`; single-flight refresh; compare-before-rotate, per session (a 401 for a request of an ended session is `SessionEnded`, never the current session's token: the credential carries the session's generation, and a rotation never joins another session's refresh); three outcomes (a transient
refresh never signs out: `RefreshOutcome.Transient` with the endpoint's `answer` gives
`RefreshVerdict.Deferred`, so calls read as the server's answer; without one, `Unavailable`, read as the connection); a refresh without an
answer is sent once more within 8 s, same credential, same single flight (`LostRefreshTest`: the backend answers a rotated token for 10 s, later it ends the session); rotated pair persisted before any waiter gets it, rotation marker before
the call; explicit sign-out runs the farewell hooks first (once per session, concurrently, one shared budget;
a refresh rejected meanwhile does not change the cause from `Logout`); the mark that it was signed out of comes before them; teardown order tokens dropped (new requests see no session at once) → vault cleared → every logout hook, concurrently, one shared `SessionConfig.logoutHookTimeout` budget → state published → event, `sessionLost` a no-op during logout, the next `adopt` waits for the teardown;
proactive refresh before `exp` on the request path (none offline); unreadable vault (a record that
exists but cannot be read) = `StorageLost`, never plaintext; a wiped or never-written vault, and an
iOS process with no Keychain at all (`errSecMissingEntitlement` / `errSecNotAvailable`: nothing can
have been written) = `Empty`, no session and no "session lost" (a write there still fails and is logged).

## A refresh without an answer (rule 4a, `LostRefreshTest`)
The backend answers a refresh token it has just rotated with the same new one for 10 s; later the old token counts as stolen
and the session is revoked. So a refresh whose connection broke is sent once more at once: only for a session that is still the current one, never
after an answer (a refusal, a 5xx, a 200 that cannot be read), and not by a cookie start, which asks again by rule 11. Another tab's
sign-in or sign-out is not known here: under cookies the browser sends what it then holds, and the answer decides (rule 13).
- The 8 s for the repetition start before the first request connects.
- The first loss is not reported as "offline" (`UnreachedReport`); it is when no repetition follows, or when that one is lost too.
- When the device is offline by another word (the system's, another call's), the repetition waits for the network, and the callers with
  it: up to 8 s, then they fail as a connection problem.
- The repetition has no deadline of its own: it ends by the transport's `TimeoutPolicy`, and the callers wait for it.

What stays uncovered; each of them can end the session:
- **A silent loss.** The connection says nothing, and the loss is noticed only by the transport's timeout (30 s). After 8 s nothing is repeated.
  If the server had rotated the token, the next refresh ends the session.
- **Both lost.** The person stays signed in and the next call tries again. If that comes more than 10 s after the rotation,
  the session ends.
- **A request delivered late.** The first request reaches the server after the repetition did. Within 10 s of the
  rotation it changes nothing; later the server takes it for a stolen token and revokes the session.
- **Killed before storing.** The server rotated the token and the process died before the new pair was in the vault: the next start
  shows the old one, usually more than 10 s later.
- **A server without a shared cache.** The 10 s are remembered in the backend's cache: when its processes do not share one, the
  repetition may meet a process that knows nothing of the first request and ends the session.
- **Two browser tabs with bearer tokens on one vault** each refresh for themselves (rule 9): one tab's rotation makes the other's
  token an old one, and nothing here lets them share it.

## A sign-in over a live session (rule 16, `AdoptOverLiveSessionTest`)
`adopt()` of another account ends the live one through the same teardown as a change of the cookies: vault, `LogoutHook`s once
with `SessionEnd.AccountChanged`, then the `SessionStartHook`s, then the new account under a new generation and
`AccountSwitched(signedInHere = true)`. What differs: no `Unauthenticated` and no `Ended` in between (a guest's upgrade must not
send the app to its sign-in screen), and the vault goes from pair to pair in one write.
- **Interrupted.** Before that write the next start is the former account; after it, the new one, whose first settled state
  sets the former account's unsent entries aside (`stapel-cache-session`). It is never "nobody", which would delete them. A
  vault that refuses the write is emptied: then the next start is nobody.
- **Not cancellable** once it began: a screen that closes with its account does not leave the app between two.
- The same account again (ids without regard to letter case), or a pair or a session that names no account: nothing ends.
- No farewell hook runs and the former account's session is not revoked on the server: nobody signed out.
- **Overtaken** (cookies). When another account is current, or there was a return (rule 15) since the last session ended, a status
  call says whose the cookies are before anybody is named; no verdict within 3 s and the answer's own account stands. `adopt`
  returns either way: `state` says who is signed in.
- The hook budget (`SessionConfig.logoutHookTimeout`) counts twice: once for the `LogoutHook`s, once for the `SessionStartHook`s.
- One account change at a time: `adopt`, rule 13 and a late discovery take turns.

## When a `SessionStartHook` runs (`RequestKeepsItsSessionTest`)
- A sign-in over nobody, or over another account; the cookies of a live session becoming another account's.
- Cookies: nobody is signed in after a session ended here, and another account is found. A sign-out while these hooks run wins:
  the account is not named, and the `LogoutHook`s run with `AccountChanged` for it.
- Not for the same account: raised from a guest under its id, signed in again over its session, or found again after it ended.
- **Not at a start.** A page loaded or an app started anew runs none, with cookies and with bearer tokens: nothing here remembers
  who was signed in before. Whoever keeps data of a person on the device stores the account id with it and compares it with the
  first settled `state` (`stapel-cache-session` does so for the cache's partitions).

## Logout hooks: the contract
- **Order.** Nothing orders the hooks among themselves: they all start at once, in the application scope. The
  cache's per-account partition wipe (`stapel-cache-session`'s `CacheSessionBinding`) is just one `LogoutHook`
  registered at its construction; it is neither before nor after an app hook, whatever the registration order
  (`CacheSessionBindingTest`). A hook must not depend on another hook having run.
- **Bound.** All hooks share `SessionConfig.logoutHookTimeout` (3 s). A hook still running then is cancelled
  and the sign-out goes on; a hook that ignores cancellation is abandoned, not awaited. A throwing hook does not
  stop the others. The state is published (and `SessionEvent.Ended` emitted) once the hooks finished or the
  budget ran out, so "signed out" is never observed with the account's cached data still present, and never
  later than the budget after the tokens were dropped.
- **Hooks cancel, they do not wait.** A hook must not wait for in-flight work: a request awaiting the verdict
  of a refresh that was just rejected is held by that very teardown, so a hook waiting for the request deadlocks
  until the budget cuts it off. Cancel the work (scopes, jobs, the realtime connection) and return. A hook
  may not call `adopt` (it waits for the teardown that runs the hook), and neither may a `SessionStartHook`.
- **Which end.** `AccountChanged` is also a sign-in made here over a live session: nobody asked to sign out.
- **Unsent work** outlives an end when `SessionManager.keepsUnsent(cause)` says so (`UnsentWorkTest`): `AccountChanged`, and a
  member's `Expired` with bearer tokens, and in a browser its `StorageLost`. A hook of yours that deletes unsent work should ask it. Under cookies `Expired` may be a
  sign-out made in another tab, and a guest cannot come back, so nothing is kept; except when the server says that this page
  may never renew (`RefreshOutcome.Rejected.unasked`), which is no sign-out, also when a start finds it. What is kept has no age limit: it waits until the
  account signs in again. A `SessionManager` of your own that does not say deletes on `Expired`.
- **The person's own sign-out deletes** whatever ends the session on the way. Requests sent before `logout()` run inside
  `signingOut(generation) { }`: a refresh refused there ends the session as `Logout`. If it had expired before the person said
  yes, the hooks get `LogoutHook.onUnsentDiscarded(accountId)` and delete what they had kept. A wrapper written without `by`
  delegates `keepsUnsent`, `signingOut` and `signingIn`.
- **Not here.** Work that needs the bearer (unregistering a push token on the server) is a `FarewellHook`.

## Signing in over an older session (rule 21, `SigningInTest`)
With cookies the answer to a refresh sets them, whoever has signed in since. A sign-in made by requests of your own, up to and
including `adopt`, runs inside `sessions.signingIn { }`; `StapelAuth`'s sign-ins do.
- It waits up to 5 s for a refresh on the wire. A refresh that comes up during it is held back until it ends, 10 s at most, and
  goes once for all who wait. A failed or cancelled sign-in leaves the session as it was. With bearer tokens nothing waits.
- When a wait runs out, a status call after the late answer says whose the cookies are, and the app follows them.
- A sign-in cancelled after its block began is followed by a look at the cookies: its answer may have set them, untold.
- A server's sign-out that is still owed is not made beside a sign-in, however long that takes, nor by a `recheck()` inside it; it is
  asked for again when the sign-in ends with nobody signed in.
- **Limit: one tab.** A refresh sent by another tab is not waited for. When it is answered last, its account's cookies stay, and this
  tab finds that out when the person or the network comes back (rule 15) or by `recheck()`.

## A sign-out holds after a restart (rules 18 and 19, `SignOutMarkTest`)
Clearing the vault can fail (an exception, its own timeout, a JavaScript error), and the process can die before it. So a
sign-out is noted first, in a store of its own: `SessionDependencies.signOutMarks`, which `sessionModule()` fills with
`platformSignOutMarks` (or yours, `SessionQualifiers.SignOutMarks`). A hand-built manager without one has no marks.
- **Order.** Mark (`signingOut` or `farewell`, before the first request) → farewell hooks and the server's sign-out → vault
  cleared → mark removed → logout hooks. Killed before the mark: nothing had begun, the person is still signed in. Killed after
  it: the pair is there and named, the next start signs nobody in and deletes it. Killed before the mark is removed: it names
  nothing that is stored, the next start removes it.
- **When the mark cannot be written** (the store throws, or does not answer in time; `OwedSignOutTest`): the refresh token goes to the slots of rule 19 and the vault is
  cleared at once, before the first request. Farewell hooks and the server's sign-out go on with the credential in memory. Called off, the pair is stored again.
- **A vault that does not answer the deletion** is waited for 3 s; the deletion goes on by itself, and the sign-out, the start and the next sign-in go on
  without it (`erasure` is `Pending`, or `Failed` without a mark). When it lands late, the pair of whoever is signed in by then is stored again. An app that
  ends between the two (normally milliseconds; longer while a sign-in is being made) starts signed out.
- **Cancelled is not called off.** When the caller of `signingOut` is cancelled in the middle, the mark stays. Where the app goes on, the manager carries the
  sign-out through itself (`revokeLater`), so `state` never says "signed in" about somebody the next start signs out. A block that returned or failed by itself
  leaves the session as it was.
- **A mark names a pair, not "the session"**: a salted 64-bit fingerprint of its refresh token. The pair of a later sign-in
  replaces the old one in one write and is not named, so it stays signed in even when the mark could not be removed.
  While the mark stands, a refresh of that session is not stored. `signingOut` that ends nothing takes the mark away.
- **What is told.** `SessionState.Unauthenticated.erasure`: `Done`, `Pending` (still in the vault, marked; each start tries
  again), `Failed` (no mark either), `Unknown` (a start could not read the mark, below). In memory the person is signed out in every case.

| End | Marked |
|---|---|
| `Logout`: the person, `signingOut`, an account closure | before anything else |
| `Expired`, `Revoked`, `AccountDisabled`, `Unknown`, `AccountChanged` by a sign-in here, `sessionLost(…)`, a browser sign-in the vault refused | when the vault fails to clear. Killed before that, the pair is refused by the server again, or the replaced account is still the one signed in: nobody asked it to leave |
| `StorageLost` at a start, the vault cannot be read now (locked, not available) | no, and nothing is deleted (`Erasure.Unknown`): nobody asked for it, and the pair may be readable next time |
| `StorageLost` at a start, the record can never be read (`VaultRead.Unreadable.lost`: its key is gone, or it is damaged) | no: the record is deleted (`Erasure.Done`), what its account had not sent waits for it |
| any end with cookies but `Logout` | no: there is no pair, and the server decided |
| the pair of `legacyVault` that cannot be deleted | under a mark of its own |

- **Under cookies** only the server can clear the credential. An offline sign-out leaves the cookies, so the mark (a fingerprint
  of the account id) stays, `erasure` is `Pending`, and a load asks for the server's sign-out before anything else: `Undetermined`
  until a server answers, then signed out. Cookies that are another account's by then remove the mark. A 408, 429 or 5xx is no answer.
- **The repeated sign-out names its account** (`TokenRefresher.revoke(null, accountId)`) when the status, or the page that saw the sign-out,
  says whose the cookies are. Refused as `OtherAccount`, a refresh tells why: somebody else has signed in (the mark goes, nothing is ended), or the
  access cookie had run out (it is sent once more). Where nobody knows the account it names none, and a sign-in made elsewhere
  between the status and the sign-out is ended with it.
- **A refresh beside a sign-out** (cookies, `LateCookiesTest`). A server that knows a session by its newest token only answers "ok" to a
  sign-out sent with the one before, and the refresh's answer then sets live cookies. So `signingOut`, and `farewell` after its hooks (with bearer tokens too), wait up to
  5 s for a refresh on the wire, for the same one once. When one is answered after that, or after the server's answer, and nobody has signed in since, the person's sign-out is
  marked and sent once more. A tab ended by another's sign-out does the same when its cookies were renewed less than 30 s before.
  When the next person has signed in by then, the answer took their cookies away: the former session is ended on the server in the same
  way, the next person's ends here too (`AccountChanged`, nobody signed in, their unsent work kept), and they sign in once more. The page
  never goes on as a session that was signed out of on it: the same `sid` in the access token is the old one, unless another tab says that this
  account has signed in again (then it is the same person); another `sid` is a sign-in made since. Limit: where the token has no `sid`, or no refresh tells it, a tab with nobody signed in takes the account it finds for a new
  sign-in. When another tab signs in and this tab's own late refresh is answered before it has asked whose that is, it shows the former one.
- **A refresher without `revoke`, or a server that always refuses it** (cookies) cannot end anything. The mark also names the session (the `sid` claim): that one stays out at every
  load, another session of the account, begun by a redirect or a link in a mail, is let in. Where the claim is missing the mark holds
  until the next load or `recheck()`, also of the same page, and `erasure` is `Failed`.
- **The server's sign-out is repeated** after `logout(generation, revokeLater = true)`: `TokenRefresher.revoke`,
  not while offline, one at a time, until the account signs in again; also by a later process, see "The owed sign-out".

Limits:
- Vault and mark store both fail: the next start signs the person in (`Erasure.Failed`).
- The mark exists and cannot be read: nobody is signed in (`StorageLost`, `Erasure.Unknown`), and nothing is deleted: not the pair,
  not the cache, not what was not sent. `recheck()`, the app's return to the front and the next start read again. A mark that is damaged for good
  stays so until somebody signs in, which replaces the pair and removes the mark; `logout()` in that state deletes both.
- Cookies, the same account signed in again meanwhile by another front end that knows no marks: signed out once more. The same
  when the page dies between the answer of a sign-in and its adoption.
- Cookies, a sign-out of a session that names no account, or before anybody was found: nothing to mark, `Failed`.
- Cookies: an open page that was signed out of offline does not repeat the call by itself (a late answer would clear the cookies
  of a new sign-in); the next load or `recheck()` does. A sign-in in another tab during that one call can lose its cookies.
- Cookies: a page closed while a refresh is on the wire, right after a sign-out the server has answered: the browser may still take the
  answer's cookies, and nothing was marked. The next load signs the person in.
- A process that dies between `farewell()` and `logout()` starts signed out.
- Killed while the vault holds an older pair than the server knows (a refresh on the wire, or refreshed pairs the vault refused):
  the next start is signed out, but has only that older pair to revoke with, and the server's session may live until it expires.

## The owed sign-out (rule 19, `OwedSignOutTest`, `OwedSignOutStoreTest`)
A bearer sign-out the server did not hear of is kept until it has: `SessionDependencies.owedSignOuts`, 4 slots, each a vault like the
session's own under `<namespace>.owed-<n>` (`platformOwedSignOutVaults`).
- **What.** The refresh token, whose it was, when, and until when. The access token is not kept. It is no session: its type offers one
  call, `TokenRefresher.revoke`, so nothing can refresh it or sign in with it, and no log or `toString` shows it.
- **Order.** Into the slot, then the vault is cleared: a process that ends in between leaves the sign-in (or its mark) or the debt.
- **For.** A member's and a guest's sign-out, a pair found under its mark, a sign-out another account's sign-in overtook, a pair
  refreshed on the way out. Not for a switch by `adopt` alone (the app may keep that pair), nor for an end the server made.
- **Told.** After the start knows who is signed in, up to 5 tries in a row (2, 5, 15, 30, 60 s; `Retry-After` is obeyed, 5 minutes at
  most), then again at the next start, sign-in, return to the app or of the network. `settleOwedSignOuts(atMost)` asks now;
  it cannot interrupt a Keystore or Keychain call that blocks.
- **Over.** Any answer but `NoAnswer`; the token's `exp`, 30 days at most, once this run of the app has asked; 60 days after the sign-out in
  any case, also on a device that was never online; the account's own next sign-in. Another account's does not. A debt dated in the future is
  dated anew when it is read, so a wrong clock keeps none for longer. One that was 60 days behind at the sign-out, or is that far ahead now, drops the debt unasked.
- **An unknown account** in the debt or in the sign-in counts as the same one: the debt is cancelled, never told, and the old session
  lives until it expires. The other way round a live session could be ended.
- **Two processes over the same slots** (a desktop app started twice): each looks before it writes or deletes, and leaves the other's
  records for the next start. Without a lock between them a write in just that moment can cost a record. The server may hear of one sign-out twice.
- **A fifth one** takes the slot of the oldest, which is then repeated in this process only.
- **No slot, or it refuses the write**: 5 tries from memory, a warning in the log, and the sign-out goes on. An app with a `TokenVault` of its own has no slots until it
  binds `SessionQualifiers.OwedSignOuts`: on the desktop the platform's is a file, which that app may have chosen to avoid.
- **What it costs.** Until the server has heard, a rooted device, or on the desktop another program of the same user, could read a live
  refresh token, as it could while the person was signed in.

## The tabs of one browser (rule 20, `OtherTabsTest`, `BrowserTabsTest`)
`SessionDependencies.otherTabs` (`platformOtherTabs`, null outside a browser) is one `localStorage` entry with the last 16 things
the tabs did: a sign-out and a sign-in, each with a salted fingerprint of the account id. The `storage` event wakes the other
tabs; a return to the tab reads the entry too, so a tab that slept needs neither the event nor the network.
- **Whose.** A tab ends its session (`SessionEnd.OtherTab`, hooks run, unsent work deleted as by any sign-out) when a sign-out of its
  account came after its own session began. The order of the entry says so, no server is asked: offline there is no answer, and
  online the question would repeat the sign-out call. Under bearer tokens the vault must also have lost the pair, or hold it marked.
- **A sign-in** makes the others look: `recheck()` with cookies; with bearer tokens the pair in a vault the tabs share is taken.
- **A session without an account id follows no other tab**: a sign-out names an account, and nothing says it is this one's. The next
  refused request or look at the cookies ends it.
- **Off:** bind `OtherTabs.None` as `SessionQualifiers.OtherTabs`.
- Not told: sign-outs of a front end that does not write the entry (the server's 401 or 4401 ends those), and tabs with a bearer
  vault each, which are sessions of their own.

## Session modes (`SessionConfig.mode`, rule 10)
| Mode | Where the credential lives | Default on |
|---|---|---|
| `SessionMode.BearerTokens` | the pair in the platform vault; `Authorization: Bearer` | Android, iOS, desktop; in a browser never by default, see below |
| `SessionMode.HttpOnlyCookies` | the backend's httpOnly cookies, in the browser's jar; the manager keeps the kind, the account id and the access expiry read from the claims of the pair an answer's body held, and drops the pair (no vault read or write) | every browser app, `ClientPlatform.Web` |

**In a browser a bearer session is the host's explicit choice** (rule 17, `BrowserBearerTest`, `RefusedPairTest` in `stapel-auth`).
Tokens in page memory are readable by every script of the page. What decides is the target the code runs on, not `ClientInfo`:
- `sessionModule()` without a mode is `HttpOnlyCookies`, also without a `StapelEnvironment` and with a hand-built `ClientInfo`
  of another platform.
- `SessionManager(...)` without a mode throws `IllegalArgumentException` when it is created. It has no graph to take the
  transport from, so it does not guess.
- The bearer mode takes both `SessionConfig(mode = SessionMode.BearerTokens)` and a `TokenVault` of the host's own. The
  platform's refuses writes. `InMemoryTokenVault` is legal: the session then ends with the page.
- A vault that refuses the pair of a sign-in fails it: state `Unauthenticated(StorageLost)`, an error in the log, nothing in
  memory, no `SessionStartHook`. `Ended(StorageLost)` comes only when a session was live; it ends too. Another
  account's gets `AccountChanged` in its `LogoutHook`s (unsent work kept), the same account's gets `StorageLost`
  (kept too, for a member: nobody signed out).
  `stapel-auth` answers `AuthError(Unsupported)`.
- A refreshed pair the host's vault refuses does not end the session: it goes on in memory, as on the other platforms.
- What a vault throws counts as a refusal whatever its type: a JavaScript error is a `Throwable`, no `Exception`. A timeout of
  the vault's own (`withTimeout` in `write` or `clear`) is a failure of the vault on every platform, not a cancellation.
- On Android, iOS and desktop a refused sign-in write is logged and the session lives until the process ends.

One manager, one set of rules: the authenticator's `credential()` is `SessionCredential.Bearer` or
`SessionCredential.Cookies(rotation)` (the rotation count is rule 3's "current token"); a refresh calls
`TokenRefresher.refresh(pair)` or `TokenRefresher.refreshCookies()`. `sessionModule()` binds the
`SessionMode` (from `SessionConfig.mode`, the browser target or the environment's client platform) that `networkModule()` builds
its transport for, and the platform `SessionHint` (the page's readable `stapel_auth_hint` cookie).
"Am I signed in" at a cookie start, by `SessionConfig.cookieProbe`:
- `HintThenStatus` (default): with the hint, the refresh endpoint; without it (a visitor, or a page on another host
  that cannot read the cookie) one `TokenRefresher.cookieStatus()` call. `WhenHinted`: nothing without the hint.
  `Always`: refresh on every start; the choice for a backend that narrows the refresh cookie's path, because the
  status call does not see that cookie. `Never`: nothing.
- States: `Initializing` → `Authenticated` / `Anonymous` (found), `Unauthenticated(null)` (a definite "nobody", no
  `SessionEvent.Ended`), or `Undetermined` (no verdict). `Undetermined` is asked again after 2, 5, 15, 30, then every
  60 s, at once when the network returns or the app comes to the front; a request made meanwhile does not wait.
  After 5 answers in a row that asking again cannot change (`RefreshOutcome.Transient.repeatable`,
  `CookieStatus.Unknown.repeatable`: false) only `recheck()` asks, and one question each time the person or the network
  comes back. The session stays unknown: no end, nothing deleted. A sign-in made meanwhile is followed by a status call
  when an older question is answered after it: that answer may have set another account's cookies.
- A refresh refused with `RefreshOutcome.Rejected(unasked = true)` (the page may never renew) ends the session and keeps
  what the account had not sent; a start that is refused so settles `Unauthenticated` with the cause.
- A refusal is logged with its code and the page's origin, never with a token or a cookie.
- `recheck()` asks now, whatever the hint says, also inside a deferred write's `deliver { }`: the question is the session's, not a call of that account. A session found late is announced as `SessionEvent.Discovered`.
- A refused refresh while `cookieStatus()` says the access cookie is valid keeps the session until that expires,
  without further proactive refreshes, and then asks again.
- **Whose cookies they are** (rules 13 and 15, `IdentityWatchTest`). Every answer that names an account is compared with the
  session's: a refresh (one that names nobody is followed by a status call), a status call, `recheck()`, the server's
  `error.409.account_mismatch` for a write (one question for all writes and sockets refused while it is open), and the status call made when the person comes back
  (`AppLifecycle.returns`: the tab is visible or the window focused again, the app in the foreground again) or the network is back. That one is
  asked by cookie sessions only, one at a time, at most every `SessionConfig.returnProbePause` (2 s); returns meanwhile are
  one more question. No verdict (offline) changes nothing.
- **Where the account id comes from.** Bearer mode: the `user_id` claim of the access token. Cookie mode: the `user_id` claim
  of the pair in the body of the sign-in or refresh answer (read, then dropped), else the profile `id` of the status call.
  Ids are compared without regard to letter case and kept as first given. Until one is known no request names an account, and
  a deferred write is not even stored: it waits for the session (`stapel-cache`).
- `logout(generation)` signs out of that session only: nothing happens to another one that took over meanwhile.
- Another account: `SessionEnd.AccountChanged` through the whole teardown (logout hooks: the account's cache partition is
  closed and wiped, its unsent `local` entries set aside, `stapel-cache-session`), then the new account under a new
  generation and `SessionEvent.AccountSwitched`. Access is never adopted under the session of someone else. A call already
  on the wire ends as the server saw it, and what it writes lands nowhere; a call still waiting, or due for a retry or a
  recovery, is not sent.
- `SessionDependencies.legacyVault` (Koin: `SessionQualifiers.LegacyVault`): the store an app's own earlier build kept
  a pair in. This library never stored one in a browser, so there is no default and no key to look for. With a cookie
  session the pair is deleted unsent; without one its refresh token is sent once, deleted first.

There is no persisted user snapshot: an offline start is `Undetermined`, not signed out.
Tested on the JVM and in the browser (`CookieSessionTest`, `CookieDiscoveryTest`, common) and on the assembled graph
(`stapel-app`'s `AssembledCookieSessionTest`).

**Known limits.** The window between a change of the cookies and the next of these looks is closed only by a server that
checks `X-Stapel-Expected-Account` (`stapel-network`); nothing polls. A tab that looks between the two sign-ins sees "nobody"
first: that is an ordinary end of the session, and unsent entries go with it. A sign-in overtaken by another tab's while nothing
says the person was away is named as answered until the next look. While a sign-in is being named (its start hooks run) the cookies are the
new account's already: a read made by nobody carries them. A hook cut off by the budget may leave the former
account's work unfinished when the next one is named (`stapel-cache-session` still finishes the wipe). The refresh request itself carries no
expected account. A refused write whose session is still this account's, with an expired access cookie, is repeated after a
refresh. `Unauthenticated(AccountChanged)` is what an app shows a notice from; this module draws none.

## Platform vaults — what is measured
| Platform | Mechanism | Proven by | Not proven |
|---|---|---|---|
| Desktop | owner-only file (`0600`, dir `0700`), atomic replace | jvm test (permissions, corrupt file → lost, unreadable file → not lost) | Windows ACL path |
| Android | AES-256-GCM key in `AndroidKeyStore`, ciphertext under `noBackupFilesDir` | host test of the envelope and file with a JVM key (no plaintext on disk, wrong key / tampered → lost, a Keystore failure → not lost) | **the Keystore itself** (needs a device; no emulator image) |
| Web | none: the vault refuses writes, so a bearer sign-in over it fails; `HttpOnlyCookies` never uses it | browser test (nothing reaches web storage, nothing stays in memory) | |
| iOS | Keychain item `AfterFirstUnlockThisDeviceOnly`; `NSUserDefaults` marker wipes it after a reinstall | simulator test of the vault logic over the Keychain seam and the reinstall wipe with real `NSUserDefaults`; **the real Keychain in a host app on the simulator**: the reference app's XCUITest (`samples/shop-mobile`, `ios-smoke.sh --uitest`) signs in, relaunches into the stored session, signs out and relaunches signed out | the Keychain on a device (accessibility class, Secure Enclave-backed storage, restore from backup); a bare simulator test process has no keychain (`errSecNotAvailable`) |

## The installation id and backups
Neither the vault, nor an owed sign-out, nor the installation id is in a device backup ([docs/device-storage.md](../../docs/device-storage.md)). The id: Android a file in
`noBackupFilesDir`, iOS the device-only store `stapel-session`; one an earlier build kept in `NSUserDefaults` moves over
unchanged, once, when `sessionModule()` starts (one under an app's own namespace: at its first `deviceId()`; `IosInstallationIdentityTest`), because a restore cannot be told from an update. The Keychain's installed
marker stays in `NSUserDefaults`: restored to a new device it finds no item, and it must go when the app is deleted.

## What not to do
- Do not refresh from a second process (app extension, widget): one process owns rotation.
- Do not call the refresh endpoint through the authenticated transport (re-entry deadlock).
- Do not read tokens for display or logging; `TokenPair.toString()` is redacted on purpose.
- Multi-account slots (AUTH's account switch) are not here yet: one active session.
