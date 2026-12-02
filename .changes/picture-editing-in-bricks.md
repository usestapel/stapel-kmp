---
level: minor
modules: [stapel-chat, stapel-chat-ui, stapel-profiles-ui]
---
Pictures are previewed and edited before they go. Chat: with an `ImageEditRenderer` in the app's graph
(`imageCodecModule()`; `ChatBrick` picks it up, or `LocalChatImageEditRenderer` for a hand-wired screen) one
picked picture opens the preview over the whole window (crop, draw, cancel, send) and confirming stages it
and sends the composer with its text (`ThreadIntent.AttachAndSend`, `ThreadViewState.sendQueued`); several
picks are staged as thumbnails, and tapping one re-opens the preview on the pristine pick with its stored
edit (`PictureToSend.edited` / `PictureEdit`, `StagedPicture.picked`); a changed edit replaces the staged
picture and restarts its upload in place (`ThreadIntent.ReplaceUpload`, `ChatUploads.replace`), an unchanged
one does nothing. `ThreadScreen(pictureConfirm = …)` hoists the preview (`ChatPictureConfirmState`).
Profiles: a picked avatar is cropped square with the circle guide first (`AvatarCropOverlay`,
`ProfileSettings(renderer = …)`), then the cropped picture is uploaded. Without a renderer both bricks behave
as before. Both descriptors register `ImageEditorBundle`.
