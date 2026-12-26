# stapel-gdpr

GDPR domain library: the generated client of the `stapel-gdpr` backend (`GdprApi`, models, typed errors, cache keys) and
closing the person's own account: asking for it, keeping what cancels it, ending the session, and cancelling it from the
sign-in screen. No Compose, no platform SDK.

Coordinates: `io.github.usestapel:stapel-gdpr` (provisional group).

```kotlin
// Koin: runtimeModule(platform), networkModule(env), sessionModule(), authModule(), gdprModule().
val closure: AccountClosure = koin.get()

// Signed in, after the person confirmed (CloseAccountPresenter does this):
closure.request()?.let(closure::close)
closure.closing.collect { /* Requested(graceEndsAt), Failed(reason), Unconfirmed, … */ }

// Signed out: the sign-in was refused with error.401.account_disabled.
closure.signInRefused(SignInIdentifier(SignInIdentifier.Kind.Email, typed))
closure.onSignIn.collect { /* Pending(graceEndsAt, canCancel), Cancelled, … */ }
closure.cancel()
```

## What an app must do

1. **Web on another origin than the API.** The gdpr service does not list `X-Closure-Token` in its CORS answer, so a browser
   refuses to send it. There, closing is not offered (`ClosureAvailability.CrossOriginPage`). Either serve the API on the
   page's origin, or add the header to `Access-Control-Allow-Headers` and say so with
   `ClosureCancellation.DeviceToken(allowedCrossOrigin = true)`, or cancel through the app's own backend
   (`ClosureCancellation.Host`).
2. Install the feature: it is off until the app adds `GdprBrick()` (`stapel-gdpr-ui`) or `gdprModule()`.
3. If the sign-in is not `stapel-auth`: bind `SignInIdentifiers`, or a closure can be cancelled only until its panel is dismissed or the app is closed;
   and call `signInRefused` from the app's own sign-in screen.
4. Decide on `ClosureOptions.confirmation`. The server asks for no confirmation: without it, whoever holds the unlocked
   device can close the account after the two steps on the screen.
