---
level: minor
modules: [stapel-ui, stapel-chat, stapel-chat-ui]
---
Photos in chat and a full-screen media viewer.

- stapel-ui: `StapelMediaViewer` (pager, pinch and double-tap zoom, drag-to-dismiss, platform back,
  announced position, RTL); the picture-picker seam `StapelImagePicker` / `LocalStapelImagePicker` /
  `PickedImage` (default `None`: offers nothing).
- stapel-chat: the `ChatUploads` seam (`MediaUploaderQueue` over a bound `MediaUploader` by default),
  `ThreadIntent.Attach` / `RetryUpload` / `RemoveUpload`, `ThreadViewState.staged` / `canAttach` /
  `canSend` / `localPictures`; sends carry `{key, type}` attachments in the staged order. Breaking:
  `ThreadViewState` gained fields (its `copy` / `componentN` changed).
- stapel-chat-ui: attach button (only with a picker), staged thumbnails with progress / retry / remove,
  send gated on stored uploads, picture-only bubbles at most 240 dp with a time badge, pending bubbles
  with the local picture, tap opens the viewer over every picture of the thread.
