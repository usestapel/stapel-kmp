---
level: minor
modules: [stapel-cache, stapel-cache-room, stapel-cache-session]
---
A cache partition no longer closes under a running storage call, which crashed the process inside SQLite (Android, iOS,
desktop) when a screen read the cache during a sign-out, an account switch or a workspace move.

- `CacheEvent` has a new case, `StorageFailed(operation, cause)`: an exhaustive `when` over `CacheEvent` needs a branch.
- Closing refuses new calls, waits for the running ones (2 s) and then closes; a call that does not end keeps its
  database open until it ends. A read caught by it answers "nothing held", never an exception.
- A wipe that failed is finished before any partition opens again, also after a restart; the partition itself does not
  open until its old data is deleted (`setAccount` and `setWorkspace` throw).
- A wipe is no longer cut off by the session's budget for sign-out hooks, and its wipe hooks run even when a partition
  could not be deleted (it still throws afterwards).
- An app partition that does not open is served from memory; app-scoped reads no longer throw for it.
- `CacheSessionBinding`: an account whose partition does not open is tried again after 3 s, then works without a stored
  cache (its `local` entries in memory only) instead of failing.
- While `setAccount` switches accounts, user-scoped reads show `Loading`.
- An own `CacheStoreFactory`: `PartitionStores.close` and `destroy` are called while reads and writes may still run. Let
  them end, refuse later ones, and throw instead of releasing anything under a running call.
- Web: a late call on a closed IndexedDB partition is refused instead of creating its database again.
