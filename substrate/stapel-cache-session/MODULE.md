# stapel-cache-session — module map

- **Provides:** `CacheSessionBinding` (an `AutoCloseable`); `stapel.cache.session.di.cacheSessionModule()`.
- **Rules, each with a test that fails when broken:**
  - `Initializing` → nothing opens; user-scoped reads wait in `Loading` (the session-ready gate);
  - a session → the account's partition opens; cold start paints the last known value first;
  - another account signs in over a live session → that session ends as under `SessionEnd.AccountChanged` below, then the new
    account's partition opens;
  - before a sign-in or an account change is published (`SessionStartHook`) the cache is told to expect an account: what is open closes,
    reads wait in `Loading` and `local` writes until the partition is open. Whoever acts on the new account's state never
    reads or writes the former one's partition, and loses no `local` entry. Bound by `SessionConfig.logoutHookTimeout`: only a
    storage that holds a partition's opening or closing longer than that lets the account be named first;
  - any session end (logout, expired, revoked, storage lost, …) → the partition is wiped from a
    `LogoutHook`, i.e. before the session publishes `Unauthenticated` (no opt-out, web parity). Hooks run
    concurrently under the session's `logoutHookTimeout`: an app hook that hangs neither delays nor skips the wipe;
  - `SessionEnd.AccountChanged`, and `Expired` of a member's bearer session (in a browser its `StorageLost` too), set the account's `local` entries (what it had not sent)
    aside for it instead of deleting them (`SessionManager.keepsUnsent`, stapel-session); every other end deletes them, held
    ones included. An expired cookie session deletes: another tab's sign-out arrives as an expiry too. An expired guest's
    deletes: it cannot come back;
  - `LogoutHook.onUnsentDiscarded` (the person signed out while the session expired by itself) → what was set aside for that
    account is deleted;
  - first settled state → partitions of other accounts are wiped, their `local` entries set aside for them (the account may
    have changed while the app was closed); no session at all → every account partition is wiped, `local` entries included
    (a sign-out may have been cut off), except what had been set aside before; but when the start ended as `Expired` with
    `keepsUnsent` (the server will not renew this page's session) the `local` entries are set aside.
    `Erasure.Unknown` (the start could not read
    whether the stored account signed out) → nothing is wiped until a later state says who is signed in, or that nobody is;
  - **unsent text that is lost all the same, with cookies:** a session that ran out while the app was closed. At the next start the
    server says only that nobody is signed in, which is also what a sign-out in another front end or deleted cookies look like. On a
    shared computer keeping the text then is worse than losing it, so it is deleted;
  - an account whose partition does not open (an unfinished wipe, a full disk) waits 3 s, its reads in `Loading` and its
    `local` writes suspended, and is tried once more. If that fails too it works without a stored cache until the session
    changes again or the app restarts: what it writes, `local` entries (an outbox, a draft) included, is in memory only, and the cache reports `CacheEvent.StorageFailed`;
  - a logout cut off by the session's hook budget still wipes, also when it was waiting for a partition to open;
  - a wipe that fails at the start does not end the binding: the cache tries it again before it opens anything.
- **Account:** `SessionState.Authenticated.accountId` / `Anonymous.accountId`, published by
  `stapel-session` from the access token's `user_id` claim (no guessing here); a session without
  one gets no account partition.
- **No age limit:** held entries stay until their account is back or signs out. **Later:** a retention window for those whose
  account never returns.
