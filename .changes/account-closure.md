---
level: minor
modules: [stapel-gdpr, stapel-gdpr-ui, stapel-auth, stapel-auth-ui, stapel-app, stapel-session]
---
Upgrade:

- No new required members. Nothing changes for an app that does not install `GdprBrick()`.
- **A web app whose API is on another origin** cannot cancel a closure with the service's token until its CORS answer has `Access-Control-Allow-Headers: X-Closure-Token`; closing is not offered there before the app says so (`ClosureCancellation.DeviceToken(allowedCrossOrigin = true)`) or cancels through its own backend (`ClosureCancellation.Host`).
- A sign-in screen of your own (`AuthScreens.SignIn`) draws the new `AuthSlots.account`, or people are not offered to cancel there.
- An app with another sign-in library binds `SignInIdentifiers`.
- `AuthSignIn` and the constructor of `AuthSlots` have a new optional parameter. Source stays compatible; rebuild what was compiled against the former version.
- Closing the account does not ask `AuthConfig.confirmSignOut`: the person has just confirmed the closing.

Closing the account, new: `stapel-gdpr` and `stapel-gdpr-ui`, pinned to stapel-gdpr 0.10.3. `GdprBrick()` adds the privacy page (`account.privacy`) where the person closes the account behind a question, and a panel on the sign-in screen that says when the account closes and cancels it. The addresses, who cancels (this device's token or the app's backend) and the app's own "confirm it is you" are `ClosureOptions`.

App: `DisabledAccountPanel`, what a brick shows on the sign-in screen about a disabled account. Auth: `AuthSignIn(disabledAccount = )` and `AuthSlots.account`; `authModule()` binds `SignInIdentifiers`. Session: `SignInIdentifiers` and `SignInIdentifier`, what an account signs in with and of which kind it is.
