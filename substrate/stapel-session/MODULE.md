# stapel-session — module map

## Provides
- `SessionManager` (+ `SessionDependencies`, `SessionConfig`, factory `SessionManager(...)`),
  `SessionState`, `SessionEnd`, `SessionKind`, `SessionEvent`, `TokenPair`, `jwtExpiry`.
- Seams: `TokenRefresher` → `RefreshOutcome.Rotated | Rejected | Transient` (implemented by the
  authenticating brick over the bare transport); `LogoutHook`.
- Vault: `TokenVault`, `StoredSession`, `VaultRead`, `TokenVaultConfig`, `InMemoryTokenVault`,
  `platformTokenVault(platform, dispatchers, config)`.
- `di.sessionModule(config, vault)`: `SessionManager`, `RequestAuthenticator`, `TokenVault`,
  `SessionScopeHandle`, `SessionSupport.Sessions` (needs a `TokenRefresher` binding: without one
  `stapelKoin` fails at start naming the sign-in brick or `noSessionsModule()`).

## Invariants (each has a test; see the KDoc of `SessionManager` for the list)
Born `Initializing`; single-flight refresh; compare-before-rotate, per session (a 401 for a request of an ended session is `SessionEnded`, never the current session's token: the credential carries the session's generation, and a rotation never joins another session's refresh); three outcomes (a transient
refresh never signs out: `RefreshOutcome.Transient` with the endpoint's `answer` gives
`RefreshVerdict.Deferred`, so calls read as the server's answer; without one, `Unavailable`, read as the connection); rotated pair persisted before any waiter gets it, rotation marker before
the call; explicit sign-out runs the farewell hooks first (once per session, concurrently, one shared budget;
a refresh rejected meanwhile does not change the cause from `Logout`); teardown order tokens dropped (new requests see no session at once) → vault cleared → every logout hook, concurrently, one shared `SessionConfig.logoutHookTimeout` budget → state published → event, `sessionLost` a no-op during logout, the next `adopt` waits for the teardown;
proactive refresh before `exp` on the request path (none offline); unreadable vault (a record that
exists but cannot be read) = `StorageLost`, never plaintext; a wiped or never-written vault, and an
iOS process with no Keychain at all (`errSecMissingEntitlement` / `errSecNotAvailable`: nothing can
have been written) = `Empty`, no session and no "session lost" (a write there still fails and is logged).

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
  may not call `adopt` (it waits for the teardown that runs the hook).
- **Not here.** Work that needs the bearer (unregistering a push token on the server) is a `FarewellHook`.

## Session modes (`SessionConfig.mode`, rule 10)
| Mode | Where the credential lives | Default on |
|---|---|---|
| `SessionMode.BearerTokens` | the pair in the platform vault; `Authorization: Bearer` | Android, iOS, desktop |
| `SessionMode.HttpOnlyCookies` | the backend's httpOnly cookies, in the browser's jar; the manager keeps the kind, the account id and the access expiry read from the claims of the pair an answer's body held, and drops the pair (no vault read or write) | `ClientPlatform.Web` |

One manager, one set of rules: the authenticator's `credential()` is `SessionCredential.Bearer` or
`SessionCredential.Cookies(rotation)` (the rotation count is rule 3's "current token"); a refresh calls
`TokenRefresher.refresh(pair)` or `TokenRefresher.refreshCookies()`. `sessionModule()` binds the
`SessionMode` (from `SessionConfig.mode` or the environment's client platform) that `networkModule()` builds
its transport for, and the platform `SessionHint` (the page's readable `stapel_auth_hint` cookie).
"Am I signed in" at a cookie start: `SessionConfig.cookieProbe` (`WhenHinted` by default) asks the refresh
endpoint when the hint is there; an answer settles the session (kind from the token's `is_anonymous`), no
answer or a refusal settles signed out without `SessionEvent.Ended`. Unlike the React client there is no
persisted user snapshot: a hinted start costs one refresh call, and an offline hinted start opens signed out.
Tested on the JVM and in the browser (`CookieSessionTest`, common) and on the assembled graph
(`stapel-app`'s `AssembledCookieSessionTest`).

## Platform vaults — what is measured
| Platform | Mechanism | Proven by | Not proven |
|---|---|---|---|
| Desktop | owner-only file (`0600`, dir `0700`), atomic replace | jvm test (permissions, corrupt file → `Unreadable`) | Windows ACL path |
| Android | AES-256-GCM key in `AndroidKeyStore`, ciphertext under `noBackupFilesDir` | host test of the envelope and file with a JVM key (no plaintext on disk, wrong key / tampered → `Unreadable`) | **the Keystore itself** (needs a device; no emulator image) |
| Web | none: the vault refuses writes; `HttpOnlyCookies` never uses it | browser test (nothing reaches web storage) | |
| iOS | Keychain item `AfterFirstUnlockThisDeviceOnly`; `NSUserDefaults` marker wipes it after a reinstall | simulator test of the vault logic over the Keychain seam and the reinstall wipe with real `NSUserDefaults`; **the real Keychain in a host app on the simulator**: the reference app's XCUITest (`samples/shop-mobile`, `ios-smoke.sh --uitest`) signs in, relaunches into the stored session, signs out and relaunches signed out | the Keychain on a device (accessibility class, Secure Enclave-backed storage, restore from backup); a bare simulator test process has no keychain (`errSecNotAvailable`) |

## What not to do
- Do not refresh from a second process (app extension, widget): one process owns rotation.
- Do not call the refresh endpoint through the authenticated transport (re-entry deadlock).
- Do not read tokens for display or logging; `TokenPair.toString()` is redacted on purpose.
- Multi-account slots (AUTH's account switch) are not here yet: one active session.
