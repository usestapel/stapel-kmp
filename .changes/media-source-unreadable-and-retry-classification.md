---
level: minor
modules: [stapel-wire, stapel-cdn, stapel-result, stapel-chat]
---
Upgrade:

- `UploadFailure.Unreadable.error` (and so what a `CdnUploader` answers through `MediaUploader` for a file it cannot read) is the new `stapel.wire.MediaSourceUnreadable`, no longer `TransportFailure.Unexpected("source unreadable: …")`. Ask for another file on that type instead of reading `detail`.
- Classify failures by `StapelError.isTransient`, not by `status == null`: a failure with no status (an unreadable file, a bug, a response that does not decode) is not one that a retry cures.
- `TransportFailure.Unexpected.remediation` is `Bug`, no longer `Retry`. A `TransportFailure.HttpStatus` other than 408 never answers `Retry` (it is `Bug` where it did).
- `isTransient` now answers true for an error that carries no `TransportFailure` (a library's own error type that delegates to its cause, a stored `ErrorSnapshot`) when its remediation asks to try again and its status is absent, 408, 429 or 5xx.

`MediaSourceUnreadable`: code `stapel.media.source_unreadable`, remediation `FixInput`, texts in en/ru/es. Chat keeps a voice message or picture whose file cannot be read as failed with that reason and does not retry it.

Server refusals (4xx) whose declared remediation is `Retry` stay not transient: the request as it is will be refused again.
