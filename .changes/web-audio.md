---
level: minor
modules: [stapel-audio, stapel-audio-platform, stapel-permissions-platform, stapel-chat, stapel-chat-ui]
---
Audio on the web: recordings live in a storage, not at a path; the browser records, meters and plays.

- audio: `AudioStorage` (`create`, `write`, `length`, `opener`, `delete`, `clear`; `AudioStorage.files(directory)`,
  `AudioStorage.memory(namespace)`) and `AudioHandle(id)`. `RecordedAudio(path, …)` →
  `RecordedAudio(handle, …, storage)`; `asFilePart()` and `delete()` suspend and `asFilePart()` is null when
  the recording is gone. `AudioSource.File(path)` → `AudioSource.Stored(handle)`. `AudioFileFormat` adds
  `WebmOpus` and `OggOpus`. Engine SPI: `RecorderEngine.start(target: AudioHandle)`, `stop()`, `abort()`
  and `PlayerEngineFactory.open(handle, events)` suspend; `FetchResult.Fetched(handle)`.
  `EngineAudioRecorder(…, storage, …)` and `EngineAudioPlayers(…, storage, …)` replace the directory.
- audio-platform: `AudioDirectories` / `audioDirectories()` → `AudioStorages(recordings, downloads)` /
  `audioStorages(platform)`; `PlatformAudio(…, storages)` and `PlatformAudio.storage`; `HttpAudioFetcher`
  takes an `AudioStorage`; `audioModule()` also binds the recordings `AudioStorage`.
- audio-platform (wasmJs, new target): the origin-private file system, `MediaRecorder` negotiated by
  `isTypeSupported` (AAC in MP4 first, then Opus), levels from a Web Audio `AnalyserNode`, playback through
  an `<audio>` element with seek and speed, focus always granted.
- permissions-platform (wasmJs): a camera or microphone grant the page received holds until the browser
  reports `denied` (one-time grants and Safari never report `granted`).
- chat: `OutboxVoice.path` → `OutboxVoice.recording` (still serialized as `path`) + `handle`;
  `ChatDependencies.recordings: AudioStorage?` (the outbox reads and deletes voice through it; `chatModule()`
  takes the bound one).
