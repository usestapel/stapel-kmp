---
level: minor
modules: [stapel-session, stapel-cache, stapel-cache-session, stapel-network, stapel-auth, stapel-auth-ui]
---
Upgrade:

- No new required members. **A sign-in as another account over a live session now ends that session first**: every `LogoutHook` runs once with `SessionEnd.AccountChanged`, and `SessionManager.adopt` returns when they are done (`SessionConfig.logoutHookTimeout` at most) and the new account is published. A hook that treats every cause as a sign-out by the person should look at the cause. `SessionState` goes from one account to the other with no `Unauthenticated` between, and `SessionEvent.Ended` is not emitted; `SessionEvent.AccountSwitched(…, signedInHere = true)` is. The first account's cached data is deleted, not kept as before; its unsent `local` entries wait for it.
- An app that refuses a sign-in while a session is alive (`already_signed_in`) needs no change.
- **An app that asks about unsent data before a sign-out** hands the question to the library: `AuthConfig(confirmSignOut = { askThePerson() })`. Every sign-out of the library's screens asks it, "Sign out" of the "already signed in" step included, which ended the session without a word. Call `StapelAuth.signOut()` from a button of your own (`rememberSignOut` does); `AuthSession.logout()` still asks nobody.
- `AuthSession.changes` has a new first event for such a sign-in: `SignedOut(previous, AccountChanged)`, then `SignedIn(next)`. A guest who becomes a member is still `Merged` or `Promoted` alone.
- A class of your own that wraps a `SessionManager` without `by` delegation passes `registerStartHook` on, and one that wraps a `ManagedStapelCache` passes `expectAccount` on. Without them the old gap stays: the new account is named a moment before its partition is open.

Session: rule 16. A process that ends between the two accounts starts as the new one, and what the first had not sent is set aside then. Under cookies a sign-in's answer that another tab's sign-in has overtaken is not taken at its word: when another account is the current one, or the person was away since the last session ended, one status call (3 s at most) says whose the cookies are, and that account is the session. New `SessionStartHook` (`SessionManager.registerStartHook`) runs right before a session is published.

Cache: `ManagedStapelCache.expectAccount()` closes the open account and lets reads and `local` writes wait for the next one. `CacheSessionBinding` calls it before a sign-in is published, so the first entry a new account reads or writes is its own; a draft written in the first moment after a sign-in is no longer lost.

Network: under cookies a read that is answered while the session asks whose the cookies are (the person just came back to the tab) is handed over after the verdict, one second later at most. An answer of another account is then dropped with the former account's partition instead of being shown. What was read and answered before the person came back is still kept as the former account's until that verdict: a read names no account, and only a server that says whose an answer is can close that.

Auth: `AuthState` never pairs one account's id with another's profile.
