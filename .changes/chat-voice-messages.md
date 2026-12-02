---
level: minor
modules: [stapel-wire, stapel-cdn, stapel-chat, stapel-chat-ui]
---
Voice messages in the chat, recorded with one continuous gesture.

- stapel-wire: `MediaPurpose.Audio`.
- stapel-cdn: `MediaPurpose.Audio` → `POST /cdn/api/v1/upload/audio/` (one POST, the file as recorded,
  reference `audio.ref`) in `CdnMediaUploader` and `CdnUploader`.
- stapel-chat: depends on stapel-audio. `ChatDependencies.media` (the bound `MediaUploader`),
  `StapelChat.canSendVoice`, `ChatThread.sendVoice`; `OutboxEntry.voice` / `OutboxVoice`: the outbox
  uploads the recording before the message and sends `{key, type: "audio", duration_ms}`, deleting the
  file once committed or discarded; `ThreadIntent.SendVoice` / `StageVoice` / `SendVoiceDraft` /
  `DiscardVoiceDraft`, `ThreadViewState.canRecord` / `voiceDraft` / `localVoices`. Breaking:
  `ThreadViewState` and `OutboxEntry` gained fields (their `copy` / `componentN` changed).
- stapel-chat-ui: `ChatAudio` / `LocalChatAudio`, `ChatVoiceState` (+ `VoicePhase`, `VoiceHint`,
  `rememberChatVoiceState`), `ThreadScreen(voice = …)`: the hold-to-record voice button (slide to
  cancel, slide up to lock, a click under a pointer), the recording pill, the voice draft, the
  permission explanation; voice bubbles with the server's waveform strip or the recorder's levels,
  seek by tap or drag, one sounding at a time, speed steps where supported. `ChatBrick` binds the
  graph's recorder and players (`maxVoiceDuration`, `onOpenSettings`) and now hands the thread
  presenter the picture queue (`ChatPresenterFactory` / `ProvideChatPresenters` /
  `ChatConversations` take `uploads`): before, a thread opened through the brick could not attach.
  New glyph ids `mic`, `play`, `pause`, `trash`.
