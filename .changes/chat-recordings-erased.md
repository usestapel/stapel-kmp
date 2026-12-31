---
level: minor
modules: [stapel-chat, stapel-chat-ui, stapel-audio, stapel-audio-platform, stapel-cache]
---
Chat: a voice recording is deleted from the device when its account signs out or loses the conversation while it is open, also when the app was closed in the middle: what is left is deleted at the next start, whether or not a chat is opened. When another account takes over, only voice messages waiting to be sent stay, for their account. Unsent recordings a closed app left behind are deleted once nothing has touched them for 3 minutes, or for 90 seconds when they are a day old; a recording in another window is left alone. Voice messages played from the server are deleted from the device whenever a session ends.

A recording is no longer ended by its time limit, or discarded as too short, because the clock of the device was set back, or forward by more than 90 seconds, while it ran; time the device sleeps does not count as recorded.

With `ChatBrick` and `audioModule()` there is nothing to do. An app that mounts `ThreadScreen` itself passes `chat.recorder(recorder, conversationId)` in `ChatAudio`; without it recordings are kept as before. A recorder of your own takes part by implementing `startIn`, a storage of your own by answering `items` and `folders` (a wrapper forwards them); without them only `clear()` of the account's folder is called. An `AudioFetcher` of your own deletes its downloads itself. With nobody signed in, `chat.recorder(…)` refuses to record.

Not deleted at once: recordings made by earlier versions, and those an app makes outside the chat, stay until their account signs out or gives up what it had not sent. Played voice messages stay until the next session ends when the app is closed before the end of a session was finished, or when the account signed out on an earlier version. A conversation the account loses while it is not open keeps its recordings on the device until the sign-out. When a guest is replaced by another account, the guest's waiting voice messages stay on the device although a guest cannot come back.

New: `StapelChat.recorder(base, conversationId)`, `AudioRecorder.startIn(storage)`, `AudioStorage.items()` and `folders()`, `ManagedStapelCache.holdsOthers()`; all have defaults.
