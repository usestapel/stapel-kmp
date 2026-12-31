# stapel-cache — module map

- **Provides:** `StapelCache` (observe / get / peek / write / update / bind / invalidate / remove), `BoundEntry`,
  `ManagedStapelCache` (setAccount / wipe / addWipeHook / onForeground / close), the builder
  `StapelCache(StapelCacheConfig)`, `QuerySpec`, `ReadPolicy` (NetworkOnly, NetworkFirst,
  CacheFirst, StaleWhileRevalidate), `Persistence`, `ReadOptions` (policy override, polling),
  `Refetch`, `CacheEvent`/`CacheObserver`, `firstSettled`; revision-synced collections
  (`revisioned`, `RevisionSpec`, `RevisionRequest`, `RevisionPage`, `RevisionCollection`, `SyncReport`);
  the storage SPI `CacheStore`, `ListStore` (list heads, rows in window order, `Long` cursors),
  `CacheStoreFactory`, `PartitionId`, `PartitionStores`, `StoredEntry`, `StoredListHead`,
  `StoredListItem`; `MemoryCacheStoreFactory`; on the web (`wasmJsMain`) the durable
  `IndexedDbCacheStoreFactory` and `cacheIndexedDbModule()` (Room's SQLite has no browser build, so
  `stapel-cache-room` has no web target).
- **Consumes:** `Resource`/`Freshness`/`StapelResult`/`StapelError` (`stapel-result`), `CacheKey`/
  `KeyPattern`/`CacheScope` (`stapel-wire`), an injected `kotlin.time.Clock`.
- **Seams:** a durable store implements `CacheStoreFactory` and passes `CacheStoreContract` and
  `ListStoreContract` (`stapel-cache-testing`); `stapel-cache-session` drives `setAccount`/`wipe` from the session.
- **Invariants:**
  - data only behind `Resource.Ready`; a failed revalidation over held data stays `Ready` with
    `refreshError`; `CacheFirst`/`NetworkFirst` never show stale data while loading;
  - one in-flight fetch per key per partition (single-flight), run in the partition's scope so a
    wipe cancels it and a late answer is never written;
  - storage keys are escaped segments each followed by U+001F (arguments marked as their own
    segment): a segment prefix is a string prefix, and a storage key decodes back to its key;
  - an entry with another response-schema hash, or one that does not decode, is a miss and is
    deleted, never an exception;
  - user-scoped reads wait (`Loading`) until `setAccount` is called; with no account they go to the
    network and are not kept; app-scoped reads never wait;
  - with `StapelCacheConfig.workspaces` (off by default) user-scoped entries live per workspace, except
    those of the `accountWide` namespaces: they wait until `setWorkspace` names one, a move restarts their
    observers in the new workspace and drops answers on their way for the old one, and an account's wipe takes
    all its workspaces (`WorkspacePartitionsTest`);
  - a `local` entry (`QuerySpec.local`: an outbox, a draft; nothing on the server brings it back) is the account's
    whatever its namespace, so no move deletes it; a write before the account is known waits for it. A value in it
    that belongs to a workspace carries its id (`stapel-wire`'s `DeferredWrite`) and is sent as it (`stapel-network`'s `deliver`);
  - `BoundEntry.accountId` is whose partition an entry is in: the maker's stamp of a `DeferredWrite`;
  - `WipeTarget.Account(id, keepLocal = true)` (another account took over) deletes the account's data and sets its `local`
    entries aside in the partition `<account>-held`. Nothing reads that one: `setAccount(id)` moves the entries back before it
    opens, a write bound before the wipe lands nowhere, and `AllAccounts` / `AllAccountsExcept` pass it by
    (`AllAccountsExcept(id, keepLocal = true)` sets the others' entries aside the same way, one account after the other). A plain
    `Account(id)` wipe and `Everything` delete it (`HeldEntriesTest`). Order: the partition takes no new work, the entries are
    copied, only then is anything deleted. The copy waits 250 ms for a running write and at most 2 s for the store, never
    for the partition's lock, so a write that does not end costs neither the entries nor the sign-out; such a write answers
    false. What an earlier sign-out still has to delete is neither kept nor given back, nor is a held copy that was given back
    already. Of several versions of an entry (memory, the partition's store, a copy another tab set aside) the newest by
    `fetchedAtMillis` is kept, and the same rule gives it back;
  - `holdsOthers()`: whether entries of an account that is not signed in are set aside; null when nobody can say (the storage
    does not answer, or the open account has no stored cache). Files such entries may name are deleted on false alone;
  - `expectAccount()`: another account is about to be named; what is open for the last one closes (nothing is deleted), and
    reads and `local` writes wait as before the first `setAccount`;
  - `setAccountUnstored(id)`: the account's partition does not open; it works in memory, and `BoundEntry.accountId` still names it.
    `StorageFailed("opening <partition>")` reports it. The event's `cause` may name a file path: keep its message out of analytics;
  - a wipe closes what is open before it lists or deletes; when a wipe hook fails, the hooks run again with the next wipe;
  - **closing a partition** (sign-out, account switch, workspace move, `close`): new reads already go elsewhere, the
    store refuses new calls, waits for the running ones and only then closes (`PartitionStores.close`, `CacheStore.kt`).
    A caller caught by it gets no exception: `peek` answers null, `observe` and a revision collection show `Loading`
    until they follow to the new partition, `update` and a bound `write`/`update` answer false (true when the write was
    already running and reached the disk). A call that does not end in time is never closed under: the move goes on,
    `CacheEvent.StorageFailed` says so, and the store closes when that call ends;
  - **a wipe cannot be cut off**: cancelling its caller (the session gives sign-out hooks 3 s) cancels the wipe hooks only.
    Every partition it covers is handed to the store at once (after the copy of held entries, if any), so the store records them all before it waits for any;
  - **a wipe that fails** runs its hooks, then throws, with the data closed. What it left is deleted before any partition
    opens again and on `setAccount(null)`, whoever calls; a partition that still cannot be deleted does not open (`setAccount`/`setWorkspace` throw for it), the
    others do and `StorageFailed` is reported. An app partition that does not open is served from memory until the app
    restarts, so an app-scoped read never throws. Across a restart the durable store keeps that promise itself
    (`stapel-cache-room`: a mark on disk). On the web the browser queues a deletion and orders a later open after it;
    a deletion the browser refused is retried in the same page, and after a reload by the session binding's first wipe;
  - `Persistence.Never` values never reach a store and are dropped with the last collector;
  - storage is explicit wiring (memory default, `Degraded` event once); `capabilities.offlineQueue`
    is `false` until the outbox exists;
  - revision collections: rows + the last synced revision (a cursor) per key in the key's partition;
    a sync publishes on completion only, pins later pages to the first page's `global_max`, keeps rows
    and revision on a failed walk or one truncated by `maxPages`, updates in place / appends / drops
    deleted ids on a delta; a schema-hash change or an undecodable row drops the list and its revision;
    `invalidate` marks stale (observed → delta sync), `remove` drops rows and revision (next sync full).
    With the memory store the first sync of a process is full, later ones deltas (same contract suite).
- **The browser store** (`IndexedDbCacheStoreFactory`): one IndexedDB database per partition
  (`stapel-cache/<partition>`), object stores `entry`, `meta`, `list_head`, `list_item` (keyed
  `[list, id]`, a `pos` index), `cursor`; every write call is one transaction run entirely in the page
  script (no Kotlin suspension inside a transaction, which IndexedDB would auto-commit); prefix ranges
  are `[p, successor(p))` by UTF-16 code unit (exact for any key, `\uFFFF` tails included); payloads
  are one character per byte; cursors are decimal strings (a `Long` does not fit a JS number); a newer
  schema version or another store format is deleted and recreated (`onDiscarded`); another tab's
  delete closes this tab's connection and the next call reopens it; a handle closed or destroyed here throws and never
  reopens the database. No waiting for running calls is needed: IndexedDB finishes a connection's transactions
  before it closes, and there is no native handle to crash on.
  `listPartitions` reads `indexedDB.databases()` (without it: the partitions this factory opened).
  Tests (Chrome): both contract suites (`stapel-cache-testing`'s `IndexedDbContractTest`), data across
  factory instances and through `StapelCache`, destroy, another tab's delete, discard
  (`IndexedDbCacheStoreTest`). Not run: Firefox, Safari, storage eviction, quota errors.
- **Not here yet (later slices):** mutations with optimistic overlays and the outbox (offline
  queue), the cache-level paged window (`PagedList`; its storage, `ListStore`, exists — the UI paging
  state machine is `stapel-mvi`'s `PagingMachine`), realtime bridge (cursors are stored by `ListStore`), typed stores, budgets/eviction
  and stats, payload cipher.
- **Rule for brick authors: write where you started.** `write` and `update` land in the account and workspace open
  when they run. Use them for a value at hand. When a request or a wait stands between the start of an operation and its
  write, take the entry first and write through it:

  ```kotlin
  val rows = cache.bind(spec)            // the partition of this moment
  val page = api.next(anchor)            // the person may move meanwhile
  rows.update { it + page.items }        // lands there, or nowhere (false)
  ```

  An object that lives longer than one operation (an open thread) keeps its entry and takes a new one only after
  checking it is back in the same account and workspace (`ThreadCore.store` in stapel-chat).
- **Do not:** add a retry loop around fetches (the transport owns retries); put credentials in a
  value; discover storage from the classpath.
- **Known limits (held entries):** a process that ends during the copy leaves the account's partition as it was, and the next
  start copies it again under another account, or deletes it, unsent entries included, when nobody is signed in; a sign-out
  cut off before the storage took note of it (IndexedDB keeps no such mark, Room does) leaves entries that a next start under
  another account keeps for their writer; an entry is one value, so of two tabs' versions the older one's additions are lost,
  and so are entries set aside before when the account then worked in memory only and wrote the same key; held entries stay on the device until their account signs in on it again or `Everything` is wiped;
  only entries stored as `local` by this version or later are found by a process that did not touch them itself; a store that
  refuses the copy loses them (the wipe still happens); with the memory store they live as long as the process.
