# stapel-auth-ui — seams and invariants

- **Material-free (R9):** only `stapel-ui` wrappers and slots; Material reaches tests only
  (`skikoTest` renders every screen with `FoundationSkin` and `Material3Skin`).
- **Stateless screens:** `SignInScreen`, `OtpCodeScreen`, `TotpChallengeScreen`,
  `ForcedPasswordChangeScreen`, `LockedScreen`, `GuestUpgradeScreen`, `SessionsScreen`,
  `SignOutConfirmDialog`, `AccountMenu`, `SetPasswordScreen`, `AccountNoticeDialog` take a state class and emit events; only typed text lives in
  the composable. The binding to the domain presenters maps presenter state → these states.
- **Bindings:** `AuthSignIn`, `AuthSessions`, `AuthAccountMenu`, `AuthGuestWall` map the domain
  presenters (`stapel.auth.presentation`) onto the screen states and events, through
  `AuthPresenterFactory` (installed by the bindings, chained to the app's factory). The screens never
  see a presenter. `AuthNavBridge` adapts the session to navigation and reopens the screens a session
  ended on when it ended involuntarily (expired, revoked), but only for the account that owned them: another
  account signing in (or one whose id is not known) starts clean (`AuthState.SignedIn.accountId`);
  navigation's reducer resets on every sign-out because it cannot see the reason.
  A member whose session ended without them sees the sign-in screen with the reason, also in an app with a public start.
  While the session is `AuthState.Undetermined` navigation waits, and `AuthBrick` draws `AuthSignIn` in place of the shell's
  spinner: "We could not open your session", with "Try again" and "Sign in" (`SignInState.unopened`), instead of the form.
  It closes by itself once the session is found. One member replacing another directly also closes the previous one's screens.
- **A lock counts down:** `OtpSignInState.Locked.retryIn`, by the presenter, which also accepts `Resend` by it; at zero
  `LockedScreen` shows "Try again" (`SignInEvent.Resend`) instead of the wait and announces it once. A lock with no known end says "later".
- **Already signed in:** `SignInStep.AlreadySignedIn` names the account and offers "Continue" and "Sign out". The
  navigation policy leaves sign-in when a session appears; `AuthBrick` goes back for a member who was on the screen
  already. A host that places `AuthSignIn` itself does that in `onSignedIn`.
- **Navigating after sign-in:** by the time `onSignedIn` runs, the new session may already have removed the sign-in
  screen's entry, and what a screen that left asks for is dropped (stapel-navigation, "Who asks"). A host that opens
  something there asks as no screen (`navigator.unbound`), and **only when nothing was waiting**: a link or a screen
  that asked for sign-in is opened again as the session appears, and `replaceAll` would close it. What waits is
  `navigator.state.value.pendingReturn`; it is cleared in the same step as the session appears, so in `onSignedIn` it
  is too late to ask. Keep the last answer from before:

  ```kotlin
  val before = remember { navigator.state.value.auth }
  var waiting by remember { mutableStateOf(navigator.state.value.pendingReturn != null) }
  LaunchedEffect(navigator) {
      navigator.state.collect { if (it.auth == before) waiting = it.pendingReturn != null }
  }
  AuthSignIn(auth, onSignedIn = { if (!waiting) navigator.unbound.replaceAll(route) })
  ```
- **A disabled account:** `AuthSignIn(disabledAccount = )` draws another library's `DisabledAccountPanel` under the notice
  at every step (`AuthSlots.account`) and tells it which identifier is refused; `AuthBrick` takes the bound one. When the
  panel resolves it, the refusal is dropped and the form is back.
- **A sign-out that left the sign-in on the device:** the sign-in screen says so and what to do (`AuthNotice.NotErased`,
  `AuthNotice.MayReturn`), after the sign-out and at each start until it is gone (`AuthState.SignedOut.toNotice()`).
- **One-time notices:** `AuthSignIn` shows what the sign-in did (password removed, contact released) through
  `AuthScreens.AccountNotice`, a dialog **over** the sign-in screen, and calls `onSignedIn` after "Continue". It is not
  a `SignInStep`, so a replaced `SignIn` screen gets it too. While a screen that tells them is composed and one is
  unread, `AuthNavBridge` does not publish the new session, so navigation keeps sign-in open. Where `AuthSignIn` is
  gone before they were read (or after a restart), `AuthSessions` draws them as banners and `AuthAccountMenu` as the
  same dialog. A host with neither reads `StapelAuth.removedCredentials` and `StapelAuth.releasedContact`, tells the
  person and calls `acknowledge()`.
- **Set a password:** offered where the server has password management, from the removed-password notice of sign-in and
  from `AuthSessions`; it replaces the screen's content, no route of its own (`AuthScreens.SetPassword`), and closes
  when another account is signed in. `AuthSessions` also makes one `GET /me/` when it opens.
- **Secrets:** password and code fields are `remember { TextFieldState() }`, never saveable (`SecretFieldsTest`).
- **Contacts to add again:** `AuthSessions` lists the kinds as text; the brick has no add-contact screen.
- **One visible refresh:** `SessionsScreen` draws its "Refresh" button under touch only; under a pointer
  `StapelPullToRefresh` draws the control itself.
- **Override table:** `AuthScreens` / `DefaultAuthScreens` / `LocalAuthScreens`. The sign-in screen
  draws its steps through `LocalAuthScreens`, so replacing a step replaces it inside the default screen.
- **Auth widgets:** `AuthSkin` through `StapelSkin.extension(AuthSkinKey)` (session row, method
  button); everything else is a `StapelSkin` slot.
- **Methods:** only `SignInMethod` members render (e-mail, phone, password). A method the client cannot
  complete (OAuth, magic link, SSO, passkey, QR) has no member and is never drawn.
- **Strings:** `AuthUiBundle` (en, ru), key names = the web pair's keys; mobile-only keys are listed in
  `AuthUiMobileOnlyKeys` and checked against the web fixture (`WebParityTest`). Error text goes through
  `stapel-result`'s ladder: register `authErrorCatalogs()` (contract English + `AuthErrorTextsRu`,
  generated by `scripts/gen_error_texts.py` from the backend's `translations/errors.ru.json`).
- **Navigation:** `authNavContribution` declares `auth.login` (`/login`), `auth.security` (`security`
  under `profiles.settings`) and the embed `auth.account_menu` (`topbar.end`) with the web manifest's
  ids, paths, placement, order and surfaces (fixture `src/jvmTest/resources/web`).
- **Layout:** `StapelPage` applies the gutter; screens never add root horizontal padding. Wider than a
  phone, the sign-in column is a bordered card (`PaneMeasure.Narrow`). Screens with their own top bar
  are avoided. Every screen and sign-in step names itself through `StapelScreenTitle`: inside a shell
  (or a titled page) the chrome's bar shows it and the screen draws no heading; hosted bare, the screen
  draws it (tag `AuthTestTags.TITLE` on the sign-in screen).
- **Descriptor:** `stapel.auth.ui.di.AuthBrick(config, platform)` is the brick's `StapelBrick`:
  `authModule(bindCacheToSession = false)`, the navigation, strings, error catalogs, the session bridge and
  the presenter factory. `nav-manifest.json` is exported from it (`exportNavManifest`, drift gate
  `checkNavManifest`, parity `checkNavParity`).
- **Tested:** each screen's states and events with both skins, the override table, skin delegation,
  named actionable nodes, one editable node for the code field, touch targets ≥ 44 dp on a phone, no
  clipped text at 200 % in en and ru.
- **Do not:** add Material or Coil; write literal user-facing text; navigate from a screen (emit an
  event); show the mock OTP code (the hint says only that nothing was sent).
