---
level: minor
modules: [stapel-session, stapel-auth, stapel-auth-ui, stapel-cache-session, stapel-push]
---
Web sessions on cookies: no verdict is no longer "signed out", and the app follows the session the browser holds.
Nothing to wire. `BearerTokens` (Android, iOS, desktop) behaves as before. What a cookie host sees:
- New state `SessionState.Undetermined` / `AuthState.Undetermined` when the start got no answer (network, 5xx, 429):
  retried after 2, 5, 15, 30, then every 60 s, and at once when the network or the foreground returns. Navigation
  waits; `AuthSignIn` shows its retry banner, not the form. An exhaustive `when` over these types needs the branch.
- `CookieProbe.HintThenStatus` is the default: without a readable hint cookie the start makes one
  `GET jwt/status/` call, so a page on another host of the site finds its session. `WhenHinted` keeps the old rule.
- A refused refresh while the access cookie is valid keeps the session until that cookie expires.
- `recheck()` on `SessionManager` and `AuthSession` asks the server now. The code sign-in uses it when the server
  refuses because the browser already holds a member's session, and finishes as signed in.
- `AuthSession.logout()` always reaches the server, with or without a local session; a failure is repeated once.
- Another account in the cookies ends the current one like a sign-out (`SessionEnd.AccountChanged`,
  `SignOutReason.AccountChanged`), then `SessionEvent.AccountSwitched` / `SessionChange.Switched`. Navigation closes
  the previous member's screens, also when one member signs in directly over another.
- `TokenRefresher.cookieStatus()` (default: none): a host's own refresher should implement it.
- An app whose earlier web build kept tokens in its own vault binds it as `SessionQualifiers.LegacyVault`; the first
  start empties it. This library never stored tokens in a browser.
