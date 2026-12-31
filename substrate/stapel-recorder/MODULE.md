# stapel-recorder — seams and invariants

## Provides
- `Recorder` / `RecorderSession` (`UnavailableRecorder` is the default; `Recorder.active` is the session that was not
  left yet), `RecorderSpec`, `RecorderCapabilities`, `RecorderState` with `reduceRecorder`, `RecordingPresence`
  (default: nothing).
- Open sets, to which a recorder, an app or a later release adds: `SourceKind`, `SourceAvailability`,
  `FinalizeReason`, `RecordingInterruption`, `RecorderFailure`, `RecorderEvent`, `FileRole`. A `when` over them needs an `else`.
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
  account the question was about. When it throws, say that the recordings are not deleted yet; they are neither shown
  nor offered any more, and the same ledger finishes the deletion. After a restart ask again.
- Watch `RecorderLedger.unreadable` and tell the person when it is not 0: something was kept that cannot be shown.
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
- A merge, a deletion and a cancel that could not be written throw and are remembered in their order: the same instance
  shows them as done, offers nothing that is to be deleted, and writes them at its next use of any kind. After a
  restart only a new call does.
- A deletion and a cancel on a full disk delete the files first, which makes room for the note.
- Every noted file has a `FileRole`: a segment, the finished track, or a role of a later release. A track without a
  duration was being written when the process ended.
- Every file is noted (`segmentOpened`) before it is written. A session deleted while it runs is remembered until its
  recorder ends it, and what it wrote meanwhile is deleted.
- `accepted` deletes no file: it is the taker's from then on.
- One `RecorderLedger` per store, in one process: nothing enforces it.

## What cannot be read
Nothing unreadable is written over.

| What | What happens |
|---|---|
| One recording that is no recording in an undamaged ledger, or one with a format this version does not know | stays in the text as it is, is not listed, is counted in `RecorderLedger.unreadable`; the others work |
| A damaged ledger: a wrong checksum (`CheckedText` of stapel-runtime), bytes that are no text, or no ledger | stays under its key (`ledger`); the work goes on under `ledger.1` and so on; counted as one; a file it mentions is not deleted |
| Fields a newer version added | carried along |
| A ledger of a newer version (`version`) | nothing is read or written: calls throw, the flows stay silent |
| The store throws (an iPhone before its first unlock) | calls throw with nothing changed; the flows say nothing, not "empty", and try again after 1 to 30 s |

Neither a damaged recording nor what a damaged ledger holds is deleted by `discardOwn`, not even the files: whose they
are cannot be told. When the ledger is damaged while a session runs, the session is not in the new one: `segmentOpened`
is false and `finish` null, as for a deleted session, and its files stay on the device unlisted. Tell the two apart by
`discarded`, which names only deleted ones.

## What a platform recorder must do
- Write `open` before the first sample; `segmentOpened` before, `segmentClosed` after each file; the finished track too.
- Note the segments as `FileRole.Segment` and the finished track as `FileRole.Track`; after a crash join segments only.
- Capture into short segments. Recover what `unfinished()` holds and report `Recovered` **each time an account becomes
  known** (nobody is at an app's start, and the list is empty then) and after a `Failed` with `kept`. Leave the own
  session alone while it records: it is in the list, marked `running`.
- `RecorderAccount.Unknown` in the middle of a recording: set `active` to null and go on recording; the same account
  back shows it again. `SignedOut` or another account: finish with `FinalizeReason.AccountChanged` and keep.
- Cancel while `Preparing` when the owner leaves: that state refuses `Finish`, and there is no sound yet.
- Journal calls wait for the disk: open the next segment while the current one still records. When `segmentOpened`
  throws, write nothing to that file, go on in the current one and try again.
- Do not cut segments shorter than about a minute: every one rewrites the whole ledger twice. Four hours of two
  sources in pieces of 10 s are about 5,800 rewrites of up to 0.4 MB (an estimate, not measured).
- Follow `RecorderJournal.discarded`: stop capturing at once, end with `RecorderFailure.Discarded`.
- Never show a permission prompt from `start`; name the `PermissionKind` in its capabilities.
- Keep `RecordingPresence` shown while a recording is being finished.

## Not here
Capture, permission prompts (stapel-permissions) and formats (stapel-audio), network, account closure. Uploads: only a
finished recording is offered, an unfinished one cannot be sent.

## Limits
- After a restart a deletion or a cancel that could neither be written nor delete the files is forgotten: the recording
  is listed again. The call threw, so the person was told. It may come back without its sound, if only the files could be
  deleted, and a finished one is in `pending` again: an uploader that finds no file says so and gives up, it does not
  retry for ever.
- A damaged ledger is told by its content at each read. If a disk answers wrongly once and rightly later, what was
  written under `ledger.1` meanwhile is not listed while `ledger` is readable; it stays on the device.
