# stapel-cache-room — module map

- **Provides:** `RoomCacheStoreFactory` (a `stapel.cache.CacheStoreFactory` whose partitions carry the
  entry store and the list store: tables `entry`, `meta`, `list_head`, `list_item`, `cursor`), `RoomCacheOptions`;
  platform entry points `RoomCacheStoreFactory(context, options)` (Android) and `RoomCacheStoreFactory(options)` (iOS);
  `desktopDataDirectory(appId)` (JVM: macOS Application Support, Windows `%LOCALAPPDATA%`, XDG data home),
  the directory `cacheRoomModule()` uses on desktop, named by the bound `StapelEnvironment.client.appId`;
  `RoomCacheOptions.ioContext` is required (the app's IO dispatcher; no ambient default, gate G-R1).
- **On the device:** the root is `stapel-runtime`'s device-only directory (Android, iOS), in no backup: [docs/device-storage.md](../../docs/device-storage.md)
  (`IosBackupTest`).
- **Seams:** `RoomCacheOptions.driver` (plug an encrypting/system `SQLiteDriver`; default bundled),
  `ioContext`, `onDiscarded` (metric hook for destructive recreation).
- **Invariants:**
  - every Room type (`CacheDatabase`, `EntryDao`, rows) is `internal`; the public surface is the factory;
  - one database file set per partition; no `WHERE account =` filtering anywhere;
  - a database never closes under a running call (Room closes busy connections, which crashes inside SQLite on every
    platform): every method of both stores runs through the partition's `CallGate`; close and destroy shut it (new calls
    throw `IllegalStateException`), wait up to 2 s on `ioContext`, then close. On timeout they throw, the database
    stays open and the last call to end closes it (and finishes the deletion), also when the wait itself was cancelled.
    Databases open and close on `ioContext`, never on the caller's thread, and not cancellably. Room's `close` spins until
    its background refresh ends, so each database has a parent job that is ended first: without it a one-thread
    `ioContext` would lock up. A new store method goes through the gate
    too, once: never nested;
  - `destroy` first leaves `<partition>.wipe` beside the directory and removes it last. Every `open`, also in a later
    process, finishes the marked deletions before it opens anything and refuses a partition that is still marked;
  - JVM: `stapel-cache/` and partition directories are `rwx------` on POSIX (tightened when found
    wider), asserted in `jvmTest`; Windows relies on the profile ACL; mobile on the app sandbox;
  - wipe = close + delete the partition directory (`.db`, `-wal`, `-shm`, `-journal`), asserted on the
    file system in tests;
  - `cache.db` version 2 adds the list tables by `MIGRATION_1_2` (entries survive the upgrade,
    `RoomMigrationTest` builds a version-1 file and opens it through the factory); any other version
    change without a migration, or a format bump = drop; a foreign identity hash (same version, other
    schema) is caught and the file recreated — Room alone would throw. A migration's statements are
    the exported schema's (Room validates the migrated file; a drift shows as a discard);
  - every `ListStore` write call is one write transaction (`withWriteTransaction`); rows carry a
    `position` per list (`replace` renumbers, `merge` appends after the maximum);
  - prefix operations use `key >= :p AND substr(key, 1, length(:p)) = :p` (exact for any key; a
    range with a sentinel upper bound misses non-ASCII keys — the contract suite catches it).
- **Schemas:** `schemas/` is committed (Room 3 requires it); it documents `cache.db` versions.
- **Tests:** `src/sqliteTest` (jvm + iOS simulator) runs `CacheStoreContract` and `ListStoreContract`
  plus file-level proofs (migration, revision collection across processes) and `CacheCloseRaceTest` (reads, writes and
  observers against sign-out, account switch and workspace move, on real threads); `jvmTest`'s
  `CloseUnderARunningCallTest` holds one statement inside the driver and covers the timeout and the failed wipe across a
  restart; Android host tests cannot load the bundled SQLite JNI library, so only `commonTest` runs
  there. Manual check on a device or an emulator (there is no device-test harness in the repo; it needs
  `androidx.test:runner` in the version catalog): in a throwaway copy of the tree call
  `withDeviceTest { instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }` on the Android target of this
  module, add `src/sqliteTest/kotlin` to `androidDeviceTest` with `stapel-cache-testing`, `kotlin-test-junit`,
  `kotlinx-coroutines-test` and `androidx.test:runner`, and run `:stapel-cache-room:connectedAndroidDeviceTest`. Do so
  after a change to `CallGate` or the close path. Android device behaviour (real `noBackupFilesDir`, file-based encryption, process kill by
  the OS) is not covered by host tests.
- **Later (not in this artifact yet):** `outbox.db` with real migrations, `RoomPartitionHost` for typed brick stores,
  budgets/eviction.
- **Do not:** expose a Room type publicly; add a `@Database` an app must declare; read the account
  id back from a directory name.
