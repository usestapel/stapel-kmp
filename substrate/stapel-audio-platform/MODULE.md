# stapel-audio-platform — seams and invariants

- **Provides:** `PlatformAudio(platform, lifecycle, clock, ids, dispatchers, fetcher, config, directories)`
  (one `AudioCoordinator` shared by its `recorder: AudioRecorder` and `players: AudioPlayers`),
  `HttpAudioFetcher` + `AudioAuth`, `AudioDirectories` / `audioDirectories(platform)`, and
  `stapel.audio.platform.di.audioModule(authHosts, config, baseUrl)` (binds `PlatformAudio` — closed with the
  application — `AudioRecorder`, `AudioPlayers`, and `HttpAudioFetcher` as `AudioFetcher` when an
  `HttpTransport` is bound; needs `runtimeModule()`, uses `networkModule()` / `sessionModule()` when present; with `authHosts` it needs a declared session wiring — `sessionModule()` or `noSessionsModule()` — and fails naming the fix without one).
  A host-relative audio URL (`/path`: the `href` a backend renders for an attachment) is resolved against
  `baseUrl` (the app's backend; the same rule as the image loader's), so a voice message from the server
  plays; without `baseUrl` such a URL fails as a network error (`HttpAudioFetcherTest`).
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
- **Permission (`MicrophoneAccess`):** answered by `stapel-permissions` — `PermissionsMicrophoneAccess(SystemPermissions)`
  maps the layer's status (granted or unsupported → `Granted`, can ask → `CanAsk`, denied or restricted →
  `DeniedPermanently`, misconfigured → `Unsupported`). `PlatformAudio(…, permissions: SystemPermissions, …)` and
  `audioModule()` (when `permissionsModule()` binds one) share the app's layer; the constructor without it builds
  the platform's permissions over the same store. The kind is `stapel-permissions-microphone`'s (a dependency of
  this artifact), so on iOS the permissions layer links AVFAudio and no other kind's framework. One prompt mechanism for the whole app: Android's prompt is
  `stapel-permissions-platform`'s activity (this artifact keeps only `RECORD_AUDIO` in its manifest; its own prompt
  activity and its private preferences are gone — an install that had recorded "denied for good" there asks once
  more, and Android answers without a dialog), "never asked" vs "refused for good" is the layer's memory. iOS:
  the layer's `AVAudioSession.recordPermission` path (iOS 8 API; `AVAudioApplication` is iOS 17 and Kotlin/Native
  imports classes as strong symbols); a missing `NSMicrophoneUsageDescription` is `Unsupported` instead of a prompt
  iOS would terminate the app for. Desktop: the layer's `Unsupported(Undetectable)` → `Granted` (macOS gates the
  input per hosting app and delivers silence until allowed).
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
    duration, seek, completion and open-failure wiring; the permission flow through the permissions layer's prompt activity
    (granted, revoked → can ask, first refusal with rationale → can ask, second refusal → denied permanently,
    no activity → no prompt). They do not prove that a device encodes, decodes or sounds.
  - iOS simulator: AVAudioPlayer decodes a generated WAV (duration exact, seek, rate) and refuses an
    undecodable `.m4a` as `Unsupported` without crashing; `AVAudioSession` activates both categories.
    **Not proven:** sounding — `AVAudioPlayer.play()` returns false in the simulator's standalone test
    process (no output route for a non-app process), so those tests print `SKIPPED …` and assert the
    rest; recording — the test process has no `NSMicrophoneUsageDescription`, so the layer answers
    `Misconfigured` (read here as `Unsupported`, never a prompt) and `start()` answers `NeedsPermission` (run with
    `SIMCTL_CHILD_STAPEL_AUDIO_LIVE_MIC=1` to try it on a simulator with access).
- **Do not:** add a media library here (ExoPlayer, JavaFX, a codec) without a ruling; read the clock or
  dispatchers (injected); reference an Objective-C class newer than iOS 15 (see above); keep more than
  one platform player open per coordinator (the core releases the previous one).
- **Not covered:** device behaviour on Android (no emulator in CI), sounding and live recording on iOS
  (simulator limits above), iOS 15 / 16 execution (no runtime image; the floor is proven by `nm`
  and `checkIosBinaries`).
