# stapel-audio-platform — seams and invariants

- **Provides:** `PlatformAudio(platform, lifecycle, clock, ids, dispatchers, fetcher, config, directories)`
  (one `AudioCoordinator` shared by its `recorder: AudioRecorder` and `players: AudioPlayers`),
  `HttpAudioFetcher` + `AudioAuth`, `AudioDirectories` / `audioDirectories(platform)`, and
  `stapel.audio.platform.di.audioModule(authHosts, config)` (binds `PlatformAudio` — closed with the
  application — `AudioRecorder`, `AudioPlayers`, and `HttpAudioFetcher` as `AudioFetcher` when an
  `HttpTransport` is bound; needs `runtimeModule()`, uses `networkModule()` / `sessionModule()` when present).
  The rules (too short, interruptions, one sounding player, bounded levels) are `stapel-audio`'s; this
  module only implements its engine SPI.
- **Formats:** Android and iOS record AAC in MPEG-4 (`.m4a`, `audio/mp4`), 44.1 kHz mono, 96 kbps (about
  12 KB per second). The desktop JVM has no AAC encoder: it records 16-bit PCM WAV (`.wav`, `audio/wav`),
  44.1 kHz mono, about 88 KB per second (≈ 8× larger), streamed to disk by a reader thread (no in-memory
  copy). **Cross-platform playback:** by the frameworks' documented formats Android (`MediaPlayer`) and
  iOS (`AVAudioPlayer`) play each other's `.m4a` and a desktop `.wav` (not proven on devices here); the
  desktop plays `.wav` (its own recordings, a WAV from anywhere) but **not `.m4a`** — a phone's voice
  message on the desktop is `PlaybackState.Failed(AudioFailure.Unsupported)` (the JDK has no AAC decoder;
  no JavaFX or codec library is added). A server-side transcode or a desktop codec is the way out.
- **Levels:** Android `MediaRecorder.getMaxAmplitude() / 32767` (peak since the previous read); iOS
  `AVAudioRecorder.averagePower(forChannel: 0)` → `10^(dB/20)` (metering enabled, `updateMeters()` per
  sample); desktop the peak |sample| / 32767 since the previous read.
- **Session / focus (`AudioFocus`):** Android — `AudioFocusRequest` (API 26+, the stream-type request
  below), `AUDIOFOCUS_GAIN_TRANSIENT` for playback, `AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE` for recording,
  speech attributes, `setWillPauseWhenDucked(true)`; any loss (permanent, transient — an incoming call —
  or may-duck) interrupts; during playback `ACTION_AUDIO_BECOMING_NOISY` (headphones unplugged)
  interrupts; a refused request (during a call) is `AudioFailure.Busy`. iOS — `AVAudioSession` category
  `Playback` to play (sounds with the silent switch on, as a deliberate tap expects), `PlayAndRecord` to
  record, mode default, no options (routing is the system default); an interruption that begins (a call,
  Siri, another app's session) and, during playback, `OldDeviceUnavailable` route changes interrupt;
  released with `setActive(false, NotifyOthersOnDeactivation)` so other apps' audio resumes. Desktop —
  always granted, never lost. Going to the background is `AppLifecycle`'s, handled by the coordinator.
- **Permission (`MicrophoneAccess`):** Android `RECORD_AUDIO` (merged from this artifact's manifest):
  the prompt runs in `StapelMicPermissionActivity` (transparent, in the manifest) started from the
  resumed activity; with none resumed, no prompt. "Don't ask again" is told apart through
  `shouldShowRequestPermissionRationale` right after a refusal and remembered in private preferences
  (granted then revoked in the settings → `CanAsk` again). iOS `AVAudioSession.recordPermission` /
  `requestRecordPermission:` (iOS 8 API, deprecated from 17 but working); a refusal is
  `DeniedPermanently`. **`AVAudioApplication` (iOS 17) is deliberately not used:** Kotlin/Native imports
  an Objective-C class as a strong symbol (`nm -m`: `(undefined) external _OBJC_CLASS_$_AVAudioApplication`,
  not weak), so the binary would fail to load on iOS 15–16 even with the call behind an OS-version
  check — an availability guard cannot protect a class reference in Kotlin/Native. Desktop: always
  `Granted` (macOS gates the input per hosting app and delivers silence until allowed).
- **iOS floor 15.0:** every symbol this module imports from AVFAudio (`AVAudioSession`, `AVAudioRecorder`,
  `AVAudioPlayer`, the category / mode / notification / key constants, `setCategory:mode:options:error:`,
  `setActive:withOptions:error:`) exists since iOS 10 or earlier; the test binary's AVFAudio imports were
  listed with `nm -m` and contain nothing newer. AVFAudio as its own framework exists from iOS 14.5.
- **Downloads (`HttpAudioFetcher`):** one GET through stapel-network's `HttpTransport` (no cookies, no
  automatic redirects); `Authorization: Bearer` only for `AudioAuth.hosts` (exact host, http/https), one
  refresh and retry on a 401; up to 3 redirects followed by hand, each target judged again (a CDN
  redirect gets no token); bodies over 25 MiB refused (`TooLarge`); stored atomically as
  `<fnv1a64(url)>.<ext>` (extension from the media type, else the URL) and served from the cache after.
  `clear()` deletes the cache — call it when the session ends (downloads may be private).
- **Files:** recordings — Android `noBackupFilesDir/stapel-audio`, iOS `Library/Application Support/stapel-audio`,
  desktop `<tmp>/stapel-audio/recordings`; the caller deletes a recording after upload
  (`RecordedAudio.delete()`). Downloads — Android `cacheDir/stapel-audio`, iOS `Library/Caches/stapel-audio`,
  desktop `<tmp>/stapel-audio/downloads`.
- **Proven where (tests in `src/{commonTest,jvmTest,androidHostTest,iosTest}`):**
  - common (jvm, Android host, iOS simulator): the fetcher's bearer-per-host, refresh-once, redirect,
    cache, size, failure and URL helpers against `FakeTransport`.
  - desktop JVM: the WAV header against an independent writer; `.m4a` → `Unsupported`; a generated WAV
    plays to its end on a real `Clip` with exact duration and seek; a live 600 ms microphone recording
    is a well-formed WAV; record → play back through the whole seam (`PlatformAudio`); the Koin graph.
    Tests that need a capture line or an output mixer **skip with the reason** (JUnit assumption) on a
    machine without one.
  - Android (Robolectric): `MediaRecorder`, `MediaPlayer` and `AudioManager` are **shadows** — the tests
    prove the encoder settings asked for (source MIC, MPEG_4, AAC, 1 channel, 44 100 Hz, 96 000 bps,
    output path) and the release on stop; focus hints, will-pause-when-ducked, loss → interruption,
    regain ≠ loss, abandon on release, refusal → null, becoming-noisy only while held; the player's
    duration, seek, completion and open-failure wiring; the permission flow through the prompt activity
    (granted, revoked → can ask, refused without rationale → denied permanently, no activity → no
    prompt). They do not prove that a device encodes, decodes or sounds.
  - iOS simulator: AVAudioPlayer decodes a generated WAV (duration exact, seek, rate) and refuses an
    undecodable `.m4a` as `Unsupported` without crashing; `AVAudioSession` activates both categories.
    **Not proven:** sounding — `AVAudioPlayer.play()` returns false in the simulator's standalone test
    process (no output route for a non-app process), so those tests print `SKIPPED …` and assert the
    rest; recording — the test process has no `NSMicrophoneUsageDescription` and its permission reads
    `DeniedPermanently`, so `start()` answers `NeedsPermission` (run with
    `SIMCTL_CHILD_STAPEL_AUDIO_LIVE_MIC=1` to try it on a simulator with access).
- **Do not:** add a media library here (ExoPlayer, JavaFX, a codec) without a ruling; read the clock or
  dispatchers (injected); reference an Objective-C class newer than iOS 15 (see above); keep more than
  one platform player open per coordinator (the core releases the previous one).
- **Not covered:** device behaviour on Android (no emulator in CI), sounding and live recording on iOS
  (simulator limits above), iOS 15 / 16 execution (no runtime image; the floor is proven by `nm`
  and `checkIosBinaries`).
