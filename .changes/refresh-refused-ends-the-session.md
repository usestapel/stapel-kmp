---
level: minor
modules: [stapel-session, stapel-cache-session, stapel-shell, stapel-app, stapel-auth, stapel-auth-ui]
---
Upgrade:

- **A sign-in screen of your own (`AuthScreens.SignIn`) must draw the new `SignInState.unopened`**: "try again" (`SignInEvent.Retry`) and a way to the form (`SignInEvent.SignInAnyway`). The compiler does not tell you: without it people see the retry of `loadError`, as before, and have no way to the form.
- An exhaustive `when` over `SignInEvent` needs the new `SignInAnyway` (show the form although the session could not be opened).
- New: `RefreshOutcome.Rejected.unasked`, `RefreshOutcome.Transient.repeatable`, `CookieStatus.Unknown.repeatable`, `SignInState.unopened`, `UnopenedSession`, `BrickSession.waiting`, `ShellConfig.waiting`. All have defaults: source stays compatible; rebuild what was compiled against the former version. A `TokenRefresher` of your own sets `repeatable = false` where asking again cannot change the answer.
- An app that draws its own wait screen for `AuthState.Undetermined` keeps it; one built with `stapelApp { }` and `AuthBrick` shows the sign-in screen there instead of the spinner.

Opening a cookie session never loads for ever. While the session is unknown the app shows "We could not open your session" with "Try again" and "Sign in" instead of an endless spinner, and leaves it by itself once the session is found. After five answers in a row that asking again cannot change (every status but 408, 429 and 5xx, and a 200 that cannot be read) the questions stop, and one more is asked each time the person or the network comes back. The state stays `Undetermined`: nobody is signed out, nothing is deleted. No network and 5xx are asked about for as long as it takes.

Session: when a question about the cookies is answered after a sign-in was made, the server is asked whose the cookies are now, and the app follows them. The late answer could put the former account's cookies under the new session.

Auth: ready for a server that answers a refresh with `error.403.refresh_origin_unproven` (this page may never renew its session): the session ends (`SignOutReason.Expired`), the sign-in screen says so, unsent work is kept, also when a start finds it. Every other 403, `error.403.forbidden` included, is what it was. A refusal is logged with its code and the page's origin.

Auth UI: a member whose session ended without them (expired, revoked, disabled) sees the sign-in screen and its reason also in an app with a public start, which used to jump to its home screen without a word. Under cookies a sign-out made in another tab arrives as an expiry and cannot be told from one, so it opens the sign-in screen too.
