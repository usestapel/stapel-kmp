---
level: minor
modules: [stapel-wire, stapel-cache, stapel-auth, stapel-cdn, stapel-chat, stapel-chat-ui, stapel-audio, stapel-audio-platform, stapel-session, stapel-cache-session, stapel-network, stapel-analytics, stapel-profiles, stapel-profiles-ui]
---
Upgrade:

- **New required parameter: `account: ActiveAccount`.** An uploader built by hand did not know whose the picture was, and sent one account's as the next. `sessionModule()` binds `ActiveAccount`; pass it on:
  - `CdnUploader(api, transcoder, …)` → `CdnUploader(api, account, transcoder, …)`
  - `CdnMediaUploader(api, imageType)` → `CdnMediaUploader(api, account, imageType)`
  - `MediaUploaderQueue(uploader, scope, purpose, parallelism)` → `MediaUploaderQueue(uploader, scope, account, purpose, parallelism)`; where `account =` was named already nothing changes. Better, drop the class: `ChatUploadsFactory.over(uploader, account)`.
  - A host that built one of these only for a second asset type or for bytes it had prepared needs none: `MediaPurpose.image("receipt")` and `CdnUploader.uploadPrepared(maker, target, file)`.
- **`AudioStorage.folder(name)` is a new required member** of a storage of your own: a storage whose `create` and `clear` keep to that part, while handles are read and deleted through any part.
- **`UploadFailure.NoAccount`** is a new value for an exhaustive `when`: the picture was handed over while nobody was signed in. Not retryable.
- `cdnModule()` and a chat with a `MediaUploader` need a bound `ActiveAccount`: `sessionModule()`, or a binding of your own: a host that wires its session itself binds `ActiveAccount` too, not only a test graph.
- An avatar picker of your own, outside the brick's screen, passes the picker on: `ProfileSettingsIntent.SetAvatar(file, pickedBy = profiles.account())`, taken when the person picks. Optional: without it the picture is the account's that is signed in when the intent is dispatched.
- An `UploadJob` is its maker's even when the coroutine that runs it names another `CallAccount`; that used to win.
- A class of your own that wraps a `SessionManager` without `by` delegation delegates two new members, `keepsUnsent(cause)` and `signingOut(generation) { }`. Without the first an expired session deletes what was not sent; without the second a sign-out may end as an expiry.
- A sign-out of your own that sends something before `SessionManager.logout()` runs inside `signingOut(generation) { }`. `StapelAuth`'s sign-outs do.
- A `LogoutHook` of yours that deletes unsent work asks `SessionManager.keepsUnsent(cause)`, and deletes what it kept in `onUnsentDiscarded(accountId)`.
- The bound `AudioStorage.clear()` deletes the signed-in account's recordings, no longer everybody's, and does nothing once nobody is signed in: `(storage as AccountAudioStorage).clear(accountId)` names the account. Neither reaches recordings made before this version. Delete those by their handles, or everything, every account's included, with `clear()` on the storage underneath: `audioStorages(platformContext).recordings.clear()`.
- Do not run one account's `UploadJob` inside another's `deliver { }`: it is sent as its maker, and its outcome settles the other account's entry.
- A picture added before the session is known is `NoAccount` for good. Call `SessionManager.awaitReady()` first.
- A refresh refused with `error.401.user_not_found` ends the session as `SessionEnd.Unknown`, not `Expired`: the account is gone, so its unsent work is deleted.

Uploads: a picture is sent as the account that was signed in when it was picked, or not at all, across a change of account, a sign-in over a live session and an expired session; it can be retried once its account is back. `UploadFailure.Rejected` is therefore retryable after `Unauthenticated`, and after `Unexpected`, as is a staged picture of the chat, whose retry did nothing. A repeated upload of the same bytes is the same asset. A raw `CdnApi.upload*` call still belongs to whoever is signed in when it is made.

Session: with bearer tokens an expired session keeps what the account had not sent, messages and recordings, until that account signs in again; there is no age limit. A guest's is deleted, for a guest cannot return. A sign-out the person confirmed deletes all of it even when the session expires on the way or while they are asked. With cookies it is deleted as before, because a sign-out in another tab looks the same. `SessionManager.keepsUnsent(cause)` is the rule.

Chat: `StapelChat.unsent` says how many messages wait and whether a composer holds text, without the network. `known` is false when the device cannot say; then ask the person: `AuthConfig(confirmSignOut = { chat.unsentNow().isEmpty || askThePerson() })`. `unsentNow()` answers within a second even when the store hangs. A sign-out deletes the account's recordings, which used to stay on the device, and nobody else's.

Audio: `AccountAudioStorage` keeps recordings apart by account; `audioModule()` uses it when there are sessions. Recordings made before stay readable.

Cache: a `local` entry the store failed to read is `Resource.Failed` with `TransportFailure.Unexpected`, no longer with the error of the fetch, as if nothing were stored.

Profiles: an avatar is uploaded and stored as the account that picked it, each pick by itself; one whose picker is not known is refused.

Analytics: `identify` with another account's hash resets every sink and the user properties first; no `identify(null)` is needed between two accounts.

Network: a refresh that is refused (a 404 of a wrong address) fails the call as `TransportFailure.Unexpected` instead of as if the call itself had been answered 404.
