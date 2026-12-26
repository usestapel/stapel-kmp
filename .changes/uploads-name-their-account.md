---
level: minor
modules: [stapel-wire, stapel-cdn, stapel-chat, stapel-chat-ui, stapel-audio, stapel-audio-platform, stapel-session, stapel-cache-session, stapel-network, stapel-analytics, stapel-profiles, stapel-profiles-ui]
---
Upgrade:

- **New required parameter: `account: ActiveAccount`.** An uploader built by hand did not know whose the picture was, and sent one account's as the next. `sessionModule()` binds `ActiveAccount`; pass it on:
  - `CdnUploader(api, transcoder, …)` → `CdnUploader(api, account, transcoder, …)`
  - `CdnMediaUploader(api, imageType)` → `CdnMediaUploader(api, account, imageType)`
  - `MediaUploaderQueue(uploader, scope, purpose, parallelism)` → `MediaUploaderQueue(uploader, scope, account, purpose, parallelism)`; where `account =` was named already nothing changes. Better, drop the class: `ChatUploadsFactory.over(uploader, account)`.
  - A host that built one of these only for a second asset type or for bytes it had prepared needs none: `MediaPurpose.image("receipt")` and `CdnUploader.uploadPrepared(maker, target, file)`.
- **`AudioStorage.folder(name)` is a new required member** of a storage of your own: a storage whose `create` and `clear` keep to that part, while handles are read and deleted through any part.
- **`UploadFailure.NoAccount`** is a new value for an exhaustive `when`: the picture was handed over while nobody was signed in. Not retryable.
- `cdnModule()` and a chat with a `MediaUploader` need a bound `ActiveAccount`: `sessionModule()`, or a binding of your own in a test graph.
- An avatar picker of your own, outside the brick's screen, passes the picker on: `ProfileSettingsIntent.SetAvatar(file, pickedBy = profiles.account())`, taken when the person picks. Optional: without it the picture is the account's that is signed in when the intent is dispatched.
- An `UploadJob` is its maker's even when the coroutine that runs it names another `CallAccount`; that used to win.
- A class of your own that wraps a `SessionManager` without `by` delegation passes `mode` on. Without it an expired cookie session is taken for a bearer one and keeps unsent messages.
- A `LogoutHook` of yours that deletes unsent work asks `SessionManager.keepsUnsent(cause)`.
- The bound `AudioStorage.clear()` deletes the signed-in account's recordings, no longer everybody's.

Uploads: a picture is sent as the account that was signed in when it was picked, or not at all, across a change of account, a sign-in over a live session and an expired session; it can be retried once its account is back. `UploadFailure.Rejected` is therefore retryable after `Unauthenticated`, and after `Unexpected`, as is a staged picture of the chat, whose retry did nothing. A repeated upload of the same bytes is the same asset. A raw `CdnApi.upload*` call still belongs to whoever is signed in when it is made.

Session: with bearer tokens an expired session keeps what the account had not sent, messages and recordings, until that account signs in again. With cookies it is deleted as before, because a sign-out in another tab looks the same. `SessionManager.keepsUnsent(cause)` is the rule.

Chat: `StapelChat.unsent` says how many messages wait and whether a composer holds text, without the network, for `AuthConfig.confirmSignOut`. A sign-out deletes the account's recordings, which used to stay on the device, and nobody else's.

Audio: `AccountAudioStorage` keeps recordings apart by account; `audioModule()` uses it when there are sessions. Recordings made before stay readable.

Profiles: an avatar is uploaded and stored as the account that picked it.

Analytics: `identify` with another account's hash resets every sink and the user properties first; no `identify(null)` is needed between two accounts.

Network: a refresh that is refused (a 404 of a wrong address) fails the call as `TransportFailure.Unexpected` instead of as if the call itself had been answered 404.
