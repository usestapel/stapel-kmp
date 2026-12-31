# stapel-recorder — seams and invariants

## Provides
- `Recorder` / `RecorderSession` (`UnavailableRecorder` is the default; `Recorder.active` is the session that was not
  left yet), `RecorderSpec`, `RecorderCapabilities`, `RecorderState` with `reduceRecorder`, `RecordingPresence`
  (default: nothing).
- Open sets, to which a recorder, an app or a later release adds: `SourceKind`, `SourceAvailability`,
  `FinalizeReason`, `RecordingInterruption`, `RecorderFailure`, `RecorderEvent`. A `when` over them needs an `else`.
- `RecorderOutbox` and `RecorderJournal`, both implemented by `RecorderLedger(store, files, account)`.

## What an app supplies
- A `DeviceOnlyStore` (`deviceOnlyStore(…, "recorder")` on Android and iOS; its own on desktop and web).
- `RecorderFiles(storage, root)`: where each area is today. Only `FileRef(area, relative path)` is stored.
- `StateFlow<RecorderAccount>` from its session: initializing or undetermined → `Unknown`, unauthenticated →
  `SignedOut`, a guest (`SessionState.Anonymous`) → `SignedIn(id, guest = true)`, else `SignedIn(id)`; a state
  without an account id → `Unknown`. **`SignedOut` with the reason `AccountChanged` → `Unknown`**: the next account is
  on its way, and a guest's recordings must not be offered for deletion just before its merge.
- Glue: collect `pending`, store each recording as `ownerAccountId`'s under its `id`, then
  `accepted(id, ownerAccountId)`. False: it was accepted before, or deleted, and then its files are gone.
- At sign-out, before the session ends: ask, and call `discardOwn(accountId)` only on "delete", with the id of the
  account the question was about.
- `merged(from, into)` on the session's explicit merge of a guest into an account, repeated until it returns.

## Rules (tests in `src/commonTest`; `LedgerMatrixTest` disturbs every call at every point where it waits)
- The owner is written when the session opens. Other accounts see and count nothing; a switch or a sign-out moves
  and deletes nothing. A list of one account is taken back before another one's is read.
- Recordings of a guest are reachable without a title, only while signed out: count, files, delete. While somebody
  is signed in, recordings of a guest that was not merged are neither shown nor counted. A guest that signs up under
  the same id stops being one the first time the ledger is used while it is signed in; keep `pending` collected.
- Only a guest's recordings merge.
- The ledger is one text, replaced whole: a change is made or not made. Files are deleted after it, and tried again at
  every use until they are gone.
- A merge that could not be written is made by the next use of the same instance; after a restart only by a new call.
- Every file is noted (`segmentOpened`) before it is written. A session deleted while it runs is remembered until its
  recorder ends it, and what it wrote meanwhile is deleted.
- `accepted` deletes no file: it is the taker's from then on.
- One `RecorderLedger` per store, in one process: nothing enforces it.

## What cannot be read
Nothing unreadable is written over.

| What | What happens |
|---|---|
| One damaged recording, or one with a format this version does not know | stays in the text as it is, is not listed, is counted in `RecorderLedger.unreadable`; the others work |
| A text that is no ledger | stays under its key (`ledger`); the work goes on under `ledger.1` and so on; counted as one |
| Fields a newer version added | carried along |
| A ledger of a newer version (`version`) | nothing is read or written: calls throw, the flows stay silent |
| The store throws (an iPhone before its first unlock) | calls throw with nothing changed; the flows say nothing, not "empty", and try again after 1 to 30 s |

A damaged recording is not deleted by `discardOwn`, not even its files: what it names cannot be told.

## What a platform recorder must do
- Write `open` before the first sample; `segmentOpened` before, `segmentClosed` after each file; the finished track too.
- Capture into short segments, and report `Recovered` for what `unfinished()` holds at start.
- When the owner is no longer signed in: set `active` to null, finish with `FinalizeReason.AccountChanged` and keep.
- Follow `RecorderJournal.discarded`: stop capturing at once, end with `RecorderFailure.Discarded`.
- Never show a permission prompt from `start`; name the `PermissionKind` in its capabilities.
- Keep `RecordingPresence` shown while a recording is being finished.

## Not here
Capture, permission prompts (stapel-permissions) and formats (stapel-audio), network, uploads, account closure.
