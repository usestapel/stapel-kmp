# stapel-cdn — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.cdn.api` (`CdnApi`,
  `CdnApiClient`, `CdnKeys`, `CdnInvalidation`, `CdnContract`), `stapel.cdn.api.model`,
  `stapel.cdn.api.error`; `api-names.lock.json` and `codegen-report.json`. Inputs: `contracts/cdn/`
  (pin to stapel-cdn 0.31.3, contract profile 2, ratchet; no overlay, no cache plan: uploads are
  mutations, nothing is cached). Regenerate with `./gradlew :stapel-cdn:stapelGenerate`;
  `stapelGenerateCheck` fails on any drift.
- **Seams:** provides `stapel.wire.MediaUploader` (declared in the substrate so that no brick depends
  on this one); consumes `stapel.image.ImageTranscoder` (bound by the app, `stapel-image-codec`); the
  wire only through `CdnApi`.

## Hand-written (`src/commonMain/kotlin`)

| Package | What |
|---|---|
| `stapel.cdn.upload` | `CdnUploader(api, transcoder, imageType, limits, policy, settle, dedup)`: the picture flow, also a `MediaUploader`; `UploadJob` (one picture, `phase: StateFlow<UploadPhase>`, `run()` resumable); `UploadQueue` (ordered, `parallelism` slots, `max`, `add` / `cancel` / `retry` / `remove` / `reorder`, `refs`, `isSettled`); `UploadTarget` (`Avatar`, `Image(assetType)`, `TypedImage(assetType)`); `UploadPhase`, `UploadFailure` (`Refused`, `Unreadable`, `Rejected`; `retryable`), `UploadedMedia`, `Ladder`, `DedupSkip`, `SettlePolicy`; `IntakeLimits` / `IntakeRefusal` (the device-side mirror in stapel-cdn's own codes) |
| `stapel.cdn.media` | `CdnMediaUploader(api, imageType)`: the bare single POST (no preparation, no dedup, no wait): `MediaPurpose.Avatar` → `upload_avatar`, `MediaPurpose.Image` → `upload_image`, `MediaPurpose.Audio` → `upload_audio`; the stored reference is the answer's `image.prefix` (`audio.ref` for audio) with source `cdn` |
| `stapel.cdn.di` | `cdnModule(imageType)` (the only Koin import): `CdnApi` on the authenticated transport, `CdnUploader` (with the app's `ImageTranscoder` when bound, `Passthrough` otherwise) as the `MediaUploader` |

## The flow

prepare (transcoder) → limits on the PREPARED file → hash (streaming SHA-256) → `check_file_exists_get`
→ hit: no bytes sent / miss: upload → settle: poll `check_file_exists_get` until `variants_status`
is `ready`, at most `SettlePolicy.attempts` × `interval` (8 × 750 ms, stapel-react's numbers).

## Invariants (each has a test that fails when broken)

- Phases run in order and the bytes hashed and sent are the prepared ones (`UploadFlowTest`).
- **Checkpoints:** a retry after a failure or a cancel never prepares, hashes, checks or sends again
  what already finished — a cancel during the check re-asks the check but does not re-hash; a cancel
  while waiting for the ladder never re-sends (`aRetryResumes…`, `aCancelDuring…`, `aCancelWhileWaiting…`).
- **Dedup:** a hit sends no bytes; a hit counts only for an image row of the same asset type
  (bytes stored as an avatar or a document are not the listing photo); without a known asset type
  there is no pre-check; a failed pre-check (401 for a guest, offline) never stops the upload.
- **Limits** apply to the prepared file (a 30 MB pick that prepares to 600 KB goes); a refusal is
  device-side, in the server's codes (`error.413.file_too_large`, `error.400.invalid_format`,
  `error.400.no_file`), sends nothing and is not retryable; an unmeasured size is never refused. The
  defaults mirror the pinned contract's prose and `LimitsMirrorTest` (jvm) re-reads it from
  `contracts/cdn/schema.json`.
- **Ladder wait** is bounded and its end (or a failed poll) is `Ladder.Pending` inside `Done`, never a failure.
- A codec that throws never costs the upload (the picture goes as picked, `KeepReason.Undecodable`);
  an unreadable pick is `Unreadable` (its `error` is `MediaSourceUnreadable`), retryable.
- **Whose upload:** an `UploadJob` belongs to the account signed in when it was made (`CdnUploader.account`, bound by
  `cdnModule()`; a `CallAccount` in the calling coroutine wins). Every step and retry runs as that account's; after a change
  of account it fails without a request. Uploads are not stored, so nothing is held for later
  (`everyStepOfAnUploadRunsAsTheAccountThatStartedIt`).
- **Queue:** at most `parallelism` run at once; a cancelled waiting item never reaches the network
  and is retryable; refs keep the display order; over-capacity and refused files are admitted as
  failed items.
- As the `MediaUploader` the flow forwards progress and answers refusals as the typed error; a
  purpose without an endpoint is refused before anything happens. `MediaPurpose.Audio` (a chat voice
  message) is one `upload_audio` POST with the file as recorded: no preparation, no `file/exists/`
  pre-check (stapel-cdn dedups audio itself and answers 200 with the held row); the reference is
  `audio.ref` (`audio/<sha256>`). Its `duration` and waveform `preview_b64` are filled by the service
  asynchronously, so the upload answer usually carries neither (`UploadFlowTest`, `CdnMediaUploaderTest`).
- The bare `CdnMediaUploader` POST and every named example of the pinned contract keep their tests
  (`CdnMediaUploaderTest`, `GeneratedContractTest`).

## Not here (v0) — stated, not hidden

- Video and file uploads through the flow (generated, callable on `CdnApi`); no purpose names them yet.
- Restoring a queue from stored refs (a reopened draft): the web pair resolves them through
  `file/exists/`; not built here.
- No UI library and no `StapelBrick`: the app installs `cdnModule()` itself.

- **As the `MediaUploader`** (the seam other bricks use) the flow returns as soon as the bytes are stored:
  it does not wait for the variant ladder (a reference is all the seam hands back), and a dedup hit closes
  the caller's progress with one report of the whole file. `UploadQueue` and `UploadJob` keep the wait.
