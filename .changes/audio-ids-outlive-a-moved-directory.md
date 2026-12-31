---
level: minor
modules: [stapel-audio, stapel-audio-platform, stapel-chat]
---
`AudioStorage` has a new required member `located`: a storage of your own that wraps another one forwards it (`override suspend fun located(handle: AudioHandle) = inner.located(handle)`); one without paths answers the handle.

Audio: a voice message waiting to be sent is no longer lost when an iOS update moves the app's container. A file storage's id is the place below its directory; ids already stored as absolute paths keep working, and no id reaches outside the directory of the storage that reads it (a chat with no storage bound takes that directory from the id itself). A voice message an earlier version marked "file missing" whose file is found can be sent again by the person; nothing sends it by itself.

Upgrade:

- Code that opened `AudioHandle.id` as a file asks `located` instead.
- An absolute path outside the storage's directory is no longer played or uploaded: `AudioSource.Stored(elsewhere)` fails, and a `RecordedAudio` from a storage other than the bound one becomes "file missing" and its file is not deleted.
- A downgrade cannot read the new ids: what waits to be sent is not found by the earlier version.
