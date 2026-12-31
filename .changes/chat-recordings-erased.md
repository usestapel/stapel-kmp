---
level: minor
modules: [stapel-chat, stapel-chat-ui, stapel-audio, stapel-audio-platform, stapel-cache]
---
Chat: a voice recording is deleted from the device when its account signs out or loses the conversation, also when the app was closed in the middle: what is left is deleted at the next start, whether or not a chat is opened. When another account takes over, only voice messages waiting to be sent stay, for their account. Unsent recordings a closed app left behind are deleted once nothing has touched them for 3 minutes; a recording in another window is left alone.

With `ChatBrick` and `audioModule()` there is nothing to do. An app that mounts `ThreadScreen` itself passes `chat.recorder(recorder, conversationId)` in `ChatAudio`; without it recordings are kept as before. A recorder of your own takes part by implementing `startIn`, a storage of your own by answering `items` and `folders` (a wrapper forwards them); without them only `clear()` of the account's folder is called.

New: `StapelChat.recorder(base, conversationId)`, `AudioRecorder.startIn(storage)`, `AudioStorage.items()` and `folders()`, `ManagedStapelCache.holdsOthers()`; all have defaults. Files recorded by earlier versions are deleted when nobody is signed in and no account's unsent messages are held on the device.
