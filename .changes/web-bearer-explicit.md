---
level: minor
modules: [stapel-session, stapel-auth]
---
session: in a browser a bearer session is an explicit choice of the host; before, a web app could be in one without asking

- **Who is affected.** Web targets only, and only those that create `SessionManager(…)` without `SessionConfig.mode`, use
  `sessionModule()` without a `StapelEnvironment`, build `ClientInfo` by hand with a platform other than `Web`, or name
  `SessionMode.BearerTokens` without a `TokenVault` of their own. They kept the token pair in page memory, where every script of
  the page can read it. `stapelApp { }` with `platformClientInfo()` is not affected. Android, iOS and desktop do not change.
- **What fails now.** `SessionManager(…)` without a mode throws `IllegalArgumentException` when it is created:
  `SessionManager(...) needs a session mode here. In a browser choose one: …`. With `SessionMode.BearerTokens` over the
  platform's vault every sign-in fails: the state is `Unauthenticated(StorageLost)`, the sign-in's result is
  `AuthError(AuthErrorReason.Unsupported)`, and the log says `sign-in failed: the TokenVault refused the token pair, …`.
- **What changes without an error.** `sessionModule()` without an environment, or with a hand-built `ClientInfo`, is in cookie
  mode in a browser. The backend must set the session cookies for the page's origin.
- **The two choices.** Cookies, the default of `sessionModule()`:

  ```kotlin
  SessionManager(deps, refresher, SessionConfig(mode = SessionMode.HttpOnlyCookies))
  ```

  or bearer tokens, with a vault of your own:

  ```kotlin
  SessionManager(SessionDependencies(vault = MyVault(), scope, clock), refresher, SessionConfig(mode = SessionMode.BearerTokens))
  // with stapelApp { }:
  session(SessionConfig(mode = SessionMode.BearerTokens))
  overrides(module { single<TokenVault> { MyVault() } })
  ```

  `InMemoryTokenVault()` is a legal vault: the session then ends with the page, and its scripts can read the tokens.
- **If your vault can fail.** In a browser a write it refuses during a sign-in ends the sign-in and the session it was made
  over; nothing stays in memory. A refused write after a refresh does not end the session.
- **Tests that run in a browser** with fake tokens name the mode too: `sessionModule(SessionConfig(mode = SessionMode.BearerTokens))`.
- No public declaration changed. `SessionEnd.StorageLost` has this second meaning in a browser.
