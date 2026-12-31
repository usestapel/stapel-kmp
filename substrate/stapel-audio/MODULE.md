# stapel-audio — seams and invariants

- **Provides:** `AudioRecorder` / `ActiveRecording` (+ `StartOutcome`, `RecordingState`, `RecordingOutcome`,
  `EndCause`, `RecorderConfig`), `AudioPlayers` / `AudioPlayer` (+ `PlaybackState`, `PlaybackSpeed`,
  `AudioSource`), `MicPermission`, `AudioFailure`, `Interruption`, `RecordedAudio` (an `AudioHandle` in an
  `AudioStorage`; `suspend asFilePart()` is the `stapel.wire.FilePart` an uploader takes, streamed from a
  file where the storage has one, null when the recording is gone), `AudioStorage` (`create`, `write`,
  `length`, `opener`, `delete`, `clear`, `folder(name)`: a part with its own `create` and `clear`; `items()` and `folders()`: what is stored in a part, null when that cannot be said; `AudioStorage.files(directory)` and `AudioStorage.memory()`; the
  browser's is stapel-audio-platform's), `AccountAudioStorage(base, account)` (recordings apart by account: `clear()` deletes the
  signed-in account's only and does nothing once nobody is signed in, `clear(accountId)` that account's; recordings made
  outside an account's folder are reached by handle or by `base.clear()`, which deletes everybody's), `AudioHandle(id)` (the id is what a caller persists: a place below
  the storage's directory, never a path to open),
  `waveformOf` / `waveformOfPcm16`; the `None` defaults; the reference implementations
  `EngineAudioRecorder`, `EngineAudioPlayers` and `AudioCoordinator` over the engine SPI in
  `stapel.audio.engine` (`RecorderEngine`, `MicrophoneAccess`, `PlayerEngineFactory` / `PlayerEngine`,
  `AudioFocus`, `AudioFetcher`), which `stapel-audio-platform` implements per platform.
- **A caller may choose the part:** `AudioRecorder.startIn(storage)` records into a `folder(…)` of the recorder's storage, or into a
  storage that wraps one: `create` runs before the microphone opens, `located` null refuses the start, `delete` is told of
  every recording that is not kept. A recorder of your own that does not implement it records where `start()` does.
  A storage that wraps another one forwards `items` and `folders` (`by base` does).
- **Nobody addresses audio by path:** engines record into and play from an `AudioHandle` the storage made
  (`RecorderEngine.start(target)`, `PlayerEngineFactory.open(handle, events)`, `FetchResult.Fetched(handle)`,
  `AudioSource.Stored(handle)`); the SPI suspends, because a browser's storage is asynchronous. An engine gets what
  `AudioStorage.located(handle)` answers: for files the absolute path of this run, else the handle itself. A storage of
  your own that wraps another one forwards `located` (a required member); one with paths of its own answers it.
- **A stored id outlives a move of the directory** (iOS moves the app's container on an update): `AudioStorage.files`
  resolves every id against its present directory. An absolute id finds the item after the last directory of the
  storage's own name, folders included, else the item of its file name directly in the storage. No id reaches outside
  the directory of the storage that reads it: `..` leads nowhere (`FileStorageTest`). An absolute path outside that
  directory is no longer played or uploaded, only the storage's own item it names by the rule above:
  `AudioSource.Stored(elsewhere)` fails, and a `RecordedAudio` of a storage other than the chat's bound one becomes
  "file missing" there, its file not deleted. A chat with no storage bound takes the directory from the stored id
  itself, so there the id decides which directory is read. An earlier version cannot read the relative ids (a downgrade).
- **Recording rules (each a test in `src/commonTest`, run on jvm, Android host, the iOS simulator and
  in Chrome with fakes, a memory storage and virtual time; `src/filesTest` covers the file storage):** `start()` never prompts — without `Granted` it answers
  `NeedsPermission(permission)` and opens nothing; one recording at a time (`Busy`); the level is
  sampled every `sampleInterval` (100 ms) on the injected clock and clamped to 0..1 (NaN → 0); the trace
  is bounded (`levelCapacity`, default 1024 values): when full, adjacent pairs merge into their peak and
  each value covers twice the time (`RecordedAudio.levelInterval`), so the whole recording is always
  covered in at most `levelCapacity` values; shorter than `minDuration` (300 ms) is `TooShort` and the
  file is deleted; `cancel()` deletes the file (also one an interruption already kept); a failed start,
  a `start()` cancelled while the microphone opens, or an unusable file leaves nothing behind; `maxDuration` (default 15 min, null = none) ends the
  recording as `EndCause.MaxDuration`. A step of the clock backwards or of more than 90 s (the clock was set, or the device
  slept) counts as one sample, so it neither ends a recording nor makes it too short.
- **Interruptions are defined:** audio focus / session lost (a phone or VoIP call, another app taking
  the audio, Siri) and the app going to the background (`stapel.runtime.AppLifecycle`) **finish the
  recording and keep it**, exactly as `stop()` would (too short stays too short), with
  `EndCause.Interrupted(cause)`; a later `stop()` returns that outcome, `cancel()` still deletes it. The UI
  chooses to send it or show it as a draft. A `start()` answered while the app is in the background (a permission
  prompt outlived the visit) does not open the microphone: the recording it hands out has ended, `Discarded` by
  `Interrupted(Background)`; so ends one the app left while the microphone was opening. A phase that has been
  `Background` since the coordinator was built (nothing reported yet) refuses nothing.
  A sounding player is **paused** by the same causes and by
  the output device going away (`Interruption.OutputRemoved`); it does not resume by itself.
- **One sound at a time:** every recorder and player built on one `AudioCoordinator` share the session.
  A player that starts pauses the one that sounded and that player releases its platform player (at
  most one platform player is open: the one that played last; a user pause keeps it for a quick
  resume). A recording pauses every player and refuses playback (the player stays `Paused`) until it
  ends. The platform session is held only while something sounds or records and given back at once
  when nothing does; a hand-over between two players keeps it active (no deactivate / activate glitch).
  A refused session (a call in progress) is `AudioFailure.Busy`. "Process-wide" means per coordinator:
  bind one per app (the platform module's Koin factory does); two coordinators do not know each other.
- **Threading:** a coordinator, its recorder and players run on one single-threaded context (the app's
  `StapelDispatchers.main`); player calls are safe from any thread and take effect in call order on that
  context (`state` reports the result); engines' blocking calls run on `StapelDispatchers.io`.
- **Waveform:** `waveformOf(levels, n)` / `waveformOfPcm16(samples, n)` give exactly `n` bars, each the
  peak of its share of the input, normalised so the loudest is 1; fewer inputs than bars repeat inputs;
  empty or silent input is all zeros.
- **Do not:** read the clock, dispatchers or a global here (time comes from the injected `Clock`);
  prompt for a permission from `start()`; keep an unbounded level list; put UI or chat knowledge here.
- **Not covered here:** platform behaviour (formats, focus, sessions, permission prompts) — see
  `stapel-audio-platform`.
