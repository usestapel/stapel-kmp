---
level: minor
modules: [stapel-session, stapel-cache-session, stapel-auth, stapel-auth-ui, stapel-realtime, stapel-network, stapel-chat]
---
session: who signed out does not come back by a restart when the token vault could not be cleared

- **A `when` without `else` needs new branches: over `LogoutResult` for `NotErased` and `MayReturn`, over `AuthNotice` for
  `NotErased`, `MayReturn` and `SignedOutInOtherTab`, over `SessionEnd` and `SignOutReason` for `OtherTab`.** Do not treat the two results as a finished sign-out: the device still holds the sign-in. An app
  with a sign-in screen of its own shows a text for them; `AuthState.SignedOut.toNotice()` picks it, also after a restart.
- **Under cookies an offline sign-out answers `NotErased`, no longer `LocalOnly`** (`MayReturn` without a mark store): the cookies are
  still in the browser. A reload then finishes the sign-out instead of signing the person in.
- **If you delete data of your own when nobody is signed in at a start**, do not under `Erasure.Unknown`: the vault or the mark of
  a sign-out could not be read, so nobody is signed in, but nobody is known to have signed out. The cache binding keeps everything then;
  `recheck()` and the next start look again.
- **If you build `SessionManager(…)` by hand**, pass `SessionDependencies(signOutMarks = platformSignOutMarks(platform, dispatchers))`.
  Without it a failed erase is reported as `Erasure.Failed` and the next start may sign the person in. `sessionModule()` does it;
  a store of your own is bound as `SessionQualifiers.SignOutMarks`.
- **If you have a `TokenVault` of your own**, `clear()` must throw when the record may still be there. Returning means it is gone.
- **If you have a `TokenRefresher` of your own**, implement `revoke(ended)`. Without it a sign-out made offline is not repeated on
  the server, and under cookies a page that was signed out of offline stays signed out until the next sign-in, cookies and all.
- **If your `SessionManager` wraps another by hand** (not with `by`), delegate `logout(generation, revokeLater)` and `signingIn(block)`.
- **If you sign in with requests of your own** and call `SessionManager.adopt` with the answer, wrap both in
  `sessions.signingIn { … }`. `StapelAuth`'s sign-ins do. Without it a refresh of the former session may set its cookies again
  after yours; the app then follows the cookies, and the person has to sign in once more.
- **What was wrong, on all platforms.** A `TokenVault.clear()` that failed was only logged, and the next start signed the person in
  again, after an offline sign-out for good. The same after a process killed during a sign-out, and in a browser with cookies
  after any offline sign-out followed by a reload.
- **Now.** A sign-out is marked before anything else, in a file apart from the tokens and outside of backups. A start that finds the
  marked pair signs nobody in and deletes it. A later sign-in is never ended by a mark. Under cookies the page stays
  `Undetermined` until the server has answered the sign-out it missed.
- `LogoutResult.LocalOnly`: the server's sign-out is repeated when the network is back, while the app runs.
- New: `SessionState.Unauthenticated.erasure` and `AuthState.SignedOut.erasure` (default `Done`, so comparing with
  `Unauthenticated(cause)` holds after a clean sign-out), `Erasure`, `RevokeOutcome`, `TokenRefresher.revoke`,
  `SessionManager.logout(generation, revokeLater)`, `platformSignOutMarks`, `SessionQualifiers.SignOutMarks`.
- **Cookies: a sign-in and a refresh of the session before it are no longer on the wire together.** The sign-in waits for the refresh,
  5 s at most; a refresh that comes up meanwhile waits for the sign-in, 10 s at most, and goes once. Beyond that the server is asked
  whose the cookies are, now also when the session before was a live one.
- An unreadable vault at a start is no longer deleted (`StorageLost` with `Erasure.Unknown`): a next start that can read it is signed
  in, and the account's cache and unsent work are kept. A sign-in replaces the record.
- **Browser: a sign-out in one tab ends the session in all of them**, at once and without the server: sockets closed, screens gone,
  sign-in with "You signed out in another tab". A tab that slept or is offline learns when it is shown again. A sign-in makes the
  other tabs look who is signed in. A hand-built manager passes `SessionDependencies(otherTabs = platformOtherTabs())`.
- `RequestAuthenticator.identityChanges` emits for a bearer session too when its account leaves, and `RealtimeClient` closes its open
  sockets then, on every platform; before, the owner of a subscription had to.
- Chat: text in a composer survives a session that ended by itself, until its account is back or another one signs in.
- Android: the platform vault's `clear()` throws when its file could not be deleted; before, that was silent.
