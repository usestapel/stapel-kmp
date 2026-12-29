---
level: minor
modules: [stapel-session, stapel-cache-session, stapel-shell, stapel-app, stapel-auth, stapel-auth-ui]
---
Upgrade:

- An exhaustive `when` over `SignInEvent` needs the new `SignInAnyway` (show the form although the session could not be opened).
- A sign-in screen of your own (`AuthScreens.SignIn`) draws the new `SignInState.unopened`: "try again" (`SignInEvent.Retry`) and a way to the form (`SignInEvent.SignInAnyway`). Without it people see the retry of `loadError`, as before, and have no way to the form.
- New: `RefreshOutcome.Rejected.unasked`, `RefreshOutcome.Transient.repeatable`, `CookieStatus.Unknown.repeatable`, `SignInState.unopened`, `UnopenedSession`, `BrickSession.waiting`, `ShellConfig.waiting`. All have defaults: source stays compatible; rebuild what was compiled against the former version. A `TokenRefresher` of your own sets `repeatable = false` where asking again cannot change the answer.
- An app that draws its own wait screen for `AuthState.Undetermined` keeps it; one built with `stapelApp { }` and `AuthBrick` shows the sign-in screen there instead of the spinner.

Auth: a refresh refused with `error.403.refresh_origin_unproven` ends the session (`SignOutReason.Expired`): the sign-in screen with its reason, unsent work kept. It used to leave a screen that looked signed in, and a start that asked for ever. Every other 403 is what it was. The code and the page's origin are logged.

Session: a cookie start stops asking by itself after five answers in a row that asking again cannot change: every status but 408, 429 and 5xx, and a 200 that cannot be read. The state stays `Undetermined`: nobody is signed out, nothing is deleted, `recheck()` asks again. No network and 5xx are asked about for as long as it takes.

Auth UI: while the session is unknown the app shows "We could not open your session" with "Try again" and "Sign in" instead of an endless spinner, and leaves it by itself once the session is found. A member whose session ended without them (expired, revoked, disabled) sees the sign-in screen and its reason also in an app with a public start, which used to jump to its home screen without a word.
