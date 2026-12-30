---
level: minor
modules: [stapel-session, stapel-cache-session, stapel-auth, stapel-auth-ui, stapel-realtime, stapel-network, stapel-chat, stapel-audio-platform]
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
  Return `VaultRead.Unreadable(reason, lost = true)` for a record that can never be read again (key gone, damaged): it is then deleted
  and a guest can begin. Without `lost` it is kept until a sign-in or `logout()`.
- **If you have a `TokenRefresher` of your own**, implement `revoke(ended, accountId)`: `Refused` for a definite 4xx only, `NoAnswer(retryAfter)` for no
  answer, 408, 429 and 5xx, `OtherAccount` when the server says that the cookies are not `accountId`'s. Without it, or where it is always
  `Refused`, a sign-out made offline is not repeated on the server. Under cookies the page then stays signed
  out of that session, cookies and all, and a new one of the same account is let in; where the access token has no `sid` claim the
  sign-out holds until the next load or `recheck()` only (`Erasure.Failed`).
- **If your `SessionManager` wraps another by hand** (not with `by`), delegate `logout(generation, revokeLater)` and `signingIn(block)`.
- **If it wraps one with `by` and overrides `logout()` or `logout(generation)`**, move what they do to
  `logout(generation, revokeLater)`: `StapelAuth` calls that one now, and the compiler says nothing.
- **If you send the server's sign-out yourself under cookies**, call `logout(generation, revokeLater = true)` when it failed. With
  `logout()` the session counts as ended there, nothing is marked, and a reload signs the person in again.
- **If you call `ensureGuest()` at every start**, it now answers an error while a stored sign-in cannot be read (`Erasure.Unknown`), as
  it does while the session is `Undetermined`: a guest would take the member's place. `logout()` deletes what cannot be read, so
  offer that, or the sign-in. A record that is lost for good does not stop the guest.
- **If you sign in with requests of your own** and call `SessionManager.adopt` with the answer, wrap both in
  `sessions.signingIn { … }`. `StapelAuth`'s sign-ins do. Without it a refresh of the former session may set its cookies again
  after yours; the app then follows the cookies, and the person has to sign in once more.
- **What was wrong, on all platforms.** A `TokenVault.clear()` that failed was only logged, and the next start signed the person in
  again, after an offline sign-out for good. The same after a process killed during a sign-out, and in a browser with cookies
  after any offline sign-out followed by a reload.
- **Now.** A sign-out is marked before anything else, in a file apart from the tokens and outside of backups. A start that finds the
  marked pair signs nobody in and deletes it. A later sign-in is never ended by a mark. Under cookies the page stays
  `Undetermined` until the server has answered the sign-out it missed.
- **Cookies: a sign-out made later cannot end the next person's session.** It names the account it is of (`X-Stapel-Expected-Account`,
  by the rules of `NetworkConfig.expectedAccount`); when the server says the cookies are somebody else's, nothing is ended.
- `LogoutResult.LocalOnly`: the server's sign-out is repeated when the network is back, while the app runs.
- New: `SessionState.Unauthenticated.erasure` and `AuthState.SignedOut.erasure` (default `Done`, so comparing with
  `Unauthenticated(cause)` holds after a clean sign-out), `Erasure`, `RevokeOutcome`, `TokenRefresher.revoke`,
  `SessionManager.logout(generation, revokeLater)`, `VaultRead.Unreadable.lost`, `platformSignOutMarks`, `SessionQualifiers.SignOutMarks`.
- **Cookies: a sign-in and a refresh of the session before it are no longer on the wire together.** The sign-in waits for the refresh,
  5 s at most; a refresh that comes up meanwhile waits for the sign-in, 10 s at most, and goes once. Beyond that the server is asked
  whose the cookies are, now also when the session before was a live one.
- **Cookies: a refresh answered beside a sign-out no longer signs the person in again.** The sign-out waits for a refresh on the wire,
  5 s at most. When one is answered later still, the server's sign-out is sent once more, also in a tab that was signed out of
  by another one; when that fails, the next load does it. If somebody else has
  signed in by then, that late answer has replaced their cookies: nobody is signed in after it, and they sign in once more.
  Not covered: a server whose access token has no `sid` claim, or a session whose `sid` no refresh could tell. There a tab whose own refresh is answered late, after a sign-out and a sign-in
  in another tab, can show the person who signed out.
- Cookies: where the status call and the refresh keep naming different accounts, one of them signed out here, the session is ended after three rounds instead of being asked about for ever.
- **A sign-out begun is finished when its caller is gone** (the screen of `rememberSignOut` left on the way): it runs in the app's
  scope, and so do your farewell and logout hooks, no longer on the caller's dispatcher. Before, it stopped half-way.
- A sign-out repeated on the server waits as long as a 429 asks for (`Retry-After`), 5 minutes at most.
- A `restore()` that is cancelled before it is done can be called again; before, the session stayed `Initializing` for good.
- A change of the account is noticed also on a return to the app right after its start; the network's return and the word of
  another tab likewise.
- A time limit inside your `TokenRefresher` (`withTimeout`) counts as no answer. Before, it cancelled whoever waited for the refresh, or the start.
- Cookies: a sign-in cancelled after its request was sent is followed by a look at whose the cookies are.
- A vault that cannot be read at a start is no longer deleted (`StorageLost` with `Erasure.Unknown`), unless the record is lost for good
  (`Erasure.Done`; its account's unsent work is kept): a next start that can read it is signed
  in, and the account's cache and unsent work are kept. It is read again when the app comes back to the front. A sign-in replaces the
  record.
- **Browser: a sign-out in one tab ends the session in all of them**, at once and without the server: sockets closed, screens gone,
  sign-in with "You signed out in another tab". A tab that slept or is offline learns when it is shown again. A sign-in makes the
  other tabs look who is signed in. A hand-built manager passes `SessionDependencies(otherTabs = platformOtherTabs())`.
- `RequestAuthenticator.identityChanges` emits for a bearer session too when its account leaves, and `RealtimeClient` closes its open
  sockets then, on every platform; before, the owner of a subscription had to.
- The "already signed in" step shows progress on the button that was pressed, and `rememberSignOut` ignores a second tap: a sign-out can
  take some seconds without a connection.
- Chat: text in a composer survives a session that ended by itself, until its account is back or another one signs in.
- Android: the platform vault's `clear()` throws when its file could not be deleted; before, that was silent.
- Audio, cookie sessions: a download repeated after a refresh no longer carries an `Authorization` header; it held the session's own
  counter, never a token.
- **Known limit, browser:** the web build and another front end at the same address (a site of another framework that shares the
  cookies) do not see each other's marks of an unfinished sign-out yet: signed out of one while offline, the other still shows the account.
