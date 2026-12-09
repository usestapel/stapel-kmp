---
level: minor
modules: [stapel-cache]
---
The web gets a durable cache: `IndexedDbCacheStoreFactory` and `cacheIndexedDbModule()` (wasmJs only).

- One IndexedDB database per partition; entries, lists and cursors with the same contract suites as the
  memory store and Room; every write call is one transaction; destroy deletes the database.
- A newer schema version or another store format is recreated empty (`onDiscarded`); another tab's delete
  closes this tab's connection and the next call reopens it.
- Wire it with `stapelApp { offline(cacheIndexedDbModule()) }`; the chat outbox then survives a reload.
