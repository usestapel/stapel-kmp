# stapel-recorder — seams and invariants

## Provides
- `Recorder` / `RecorderSession` (`UnavailableRecorder` is the default), `RecorderSpec`, `SourceKind` (open),
  `RecorderCapabilities`, `RecorderState` with `reduceRecorder`, `RecorderEvent`, `RecordingPresence` (default: nothing).
- `RecorderOutbox` and `RecorderJournal`, both implemented by `RecorderLedger(store, files, account)`.

## What an app supplies
- A `DeviceOnlyStore` (`deviceOnlyStore(…, "recorder")` on Android and iOS; its own on desktop and web).
- `RecorderFiles(storage, root)`: where each area is today. Only `FileRef(area, relative path)` is stored.
- `StateFlow<RecorderAccount>` from its session: initializing or undetermined → `Unknown`, unauthenticated →
  `SignedOut`, a guest (`SessionState.Anonymous`) → `SignedIn(id, guest = true)`, else `SignedIn(id)`; a state
  without an account id → `Unknown`.
- Glue: collect `pending`, store each recording as `ownerAccountId`'s under its `id`, then `accepted(id)`.
- At sign-out, before the session ends: ask, and call `discardOwn()` only on "delete".
- `merged(from, into)` on the session's explicit merge of a guest into an account. No such change exists in
  stapel-session yet, so the app calls it from its own sign-in until one does.

## Rules (tests in `src/commonTest`)
- The owner is written when the session opens. Other accounts see and count nothing; a switch or a sign-out moves
  and deletes nothing.
- Recordings of a guest are reachable without a title, only while signed out: count, files, delete. A guest that
  signs up under the same id stops being one the first time the ledger is used while it is signed in; keep
  `pending` collected.
- A merge or a delete is noted first and finished on the next use if it was cut off.
- `accepted` deletes no file: it is the taker's from then on.
- One `RecorderLedger` per store.

## What a platform recorder must do
Write `open` before the first sample, close segments at intervals, finish and keep a running recording when the
account signs out, and report `Recovered` for what `unfinished()` holds at start.

## Not here
Capture, permissions and formats (stapel-audio), network, uploads, account closure.
