# stapel-recorder

The seam of long, multi-source recordings: what to record, what a platform can do, a session state machine, a
segment journal and a durable outbox of finished files. No platform records yet; `UnavailableRecorder` is the
default. See [MODULE.md](MODULE.md).

Coordinates: `io.github.usestapel:stapel-recorder` (provisional group).

```kotlin
val ledger = RecorderLedger(deviceOnlyStore(context, dispatchers, "recorder"), RecorderFiles(storage, ::folderOf), account)
ledger.pending.collect { list -> list.forEach { store(it); ledger.accepted(it.id, it.ownerAccountId) } }
```
