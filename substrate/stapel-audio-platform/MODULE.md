# stapel-audio-platform — seams and invariants

- **Provides:** `PlatformAudio(platform, lifecycle, clock, ids, dispatchers, fetcher, config, storages)`
  (one `AudioCoordinator` shared by its `recorder: AudioRecorder` and `players: AudioPlayers`; `storage` is
  where its recordings live), `HttpAudioFetcher` + `AudioAuth`, `AudioStorages(recordings, downloads)` /
  `audioStorages(platform)`, and
  `stapel.audio.platform.di.audioModule(authOrigins, config, baseUrl)` (binds `PlatformAudio` — closed with the
  application — `AudioRecorder`, `AudioPlayers`, the recordings `AudioStorage` (the chat outbox reads and
  deletes voice through it), and `HttpAudioFetcher` as `AudioFetcher` when an
  `HttpTransport` is bound; needs `runtimeModule()`, uses `networkModule()` / `sessionModule()` when present; with `authOrigins` it needs a declared session wiring — `sessionModule()` or `noSessionsModule()` — and fails naming the fix without one).
  A host-relative audio URL (`/path`: the `href` a backend renders for an attachment) is resolved against
  `baseUrl` (the app's backend; the same rule as the image loader's), so a voice message from the server
  plays; without `baseUrl` such a URL fails as a network error (`HttpAudioFetcherTest`).
  **From the environment:** `environmentAudioModule(authModules, baseUrlModule, config)` is the same graph with
  the origins and the base URL read from the bound `StapelEnvironment` (`networkModule(environment)`) when the
  audio is first injected: `authModules` names the environment modules whose origins get the bearer (null =
  every endpoint the environment names, an empty set = no token), `baseUrlModule` the module whose endpoint
  resolves host-relative URLs (null = the default endpoint). No environment bound fails at injection naming
  `networkModule(environment)`; a module the environment lacks fails naming it (`DesktopAudioTest`).
  The rules (too short, interruptions, one sounding player, bounded levels) are `stapel-audio`'s; this
  module only implements its engine SPI.
- **Storage (`AudioStorages`):** Android, iOS and the desktop keep files (`AudioStorage.files`, a handle is
  the place below the directory, an account's folder included; one with an absolute path, as earlier versions
  stored, finds the same item after the directory moved): recordings in `noBackupFilesDir/stapel-audio`, `Application Support/stapel-audio`,
  `<tmp>/stapel-audio/recordings`; downloads in the cache directory. The browser keeps both in the
  origin-private file system (`navigator.storage.getDirectory()`, `stapel-audio/recordings`,
  `stapel-audio/downloads`; a handle is the path below the OPFS root, so it survives a reload), and in
  memory where the page has none (an insecure origin). `OpfsAudioStorage` never throws: a quota or a lock
  answers false / -1 / null, a listing (`items`, `folders`) null; a directory that is not there lists as empty.
  With `sessionModule()` the bound recordings are kept apart by account (`AccountAudioStorage`, a folder per account below the
  same directory); recordings made before that stay readable and deletable by their handle. No `clear()` of the bound storage reaches them:
  `audioStorages(platformContext).recordings.clear()` does, and deletes every account's. The module binds `AudioStorages`:
  replace that one binding to keep audio elsewhere.
- **Browser (wasmJs):** recording is `getUserMedia({audio: {echoCancellation, noiseSuppression}})` +
  `MediaRecorder` with 250 ms chunks, assembled and written to storage on stop; the type is negotiated
  with `MediaRecorder.isTypeSupported` in the order `audio/mp4;codecs=mp4a.40.2` (AAC, `.m4a`),
  `audio/webm;codecs=opus` (`.webm`), `audio/ogg;codecs=opus` (`.ogg`), `audio/webm`. Plain `audio/mp4`
  is never asked for (Chromium muxes Opus into it, which Apple players cannot open). The level is the peak
  of a Web Audio `AnalyserNode` on the same stream. Playback is an `<audio>` element over a `blob:` URL of
  the stored bytes: seek is `currentTime`, speed `playbackRate` (`speedSupported`), a WebM without a
  duration is seeked past its end once so the browser computes it. Focus is `AudioFocus.Always` (a page has
  no shared session; leaving the page is the coordinator's lifecycle rule). The microphone is the
  permissions layer's `microphone` kind: a grant the page received holds until the browser reports
  `denied` (Chrome's "allow this time" and Safari never report `granted`). A recorder that fails after the microphone was
  given stops its tracks.
  Tests (`BrowserAudioTest`, ChromeHeadless with `--use-fake-device-for-media-stream
  --use-fake-ui-for-media-stream`, set by `STAPEL_FAKE_MEDIA=1` on this module's test task): the format
  matrix printed, OPFS kept for a fresh instance and cleared, a 2.5 s recording through `PlatformAudio`
  (real encoded bytes, analyser levels from the fake beep, the upload part), reopened by its id and played
  to the end at 2× after a seek, a forced WebM recording's duration, a missing item failing without a throw.
  Firefox and Safari are not run.
- **Formats:** Android and iOS record AAC in MPEG-4 (`.m4a`, `audio/mp4`), 44.1 kHz mono, 96 kbps (about
  12 KB per second). The desktop JVM has no AAC encoder: it records 16-bit PCM WAV (`.wav`, `audio/wav`),
  44.1 kHz mono, about 88 KB per second (≈ 8× larger), streamed to disk by a reader thread (no in-memory
  copy). **Cross-platform playback:** by the frameworks' documented formats Android (`MediaPlayer`) and
  iOS (`AVAudioPlayer`) play each other's `.m4a` and a desktop `.wav` (not proven on devices here); the
  desktop plays `.wav` (its own recordings, a WAV from anywhere) but **not `.m4a`** — a phone's voice
  message on the desktop is `PlaybackState.Failed(AudioFailure.Unsupported)` (the JDK has no AAC decoder;
  no JavaFX or codec library is added). A server-side transcode or a desktop codec is the way out.
  **The browser matrix** (Chrome 151 measured; the rest from the vendors' documentation, not run): Chromium
  records AAC `.m4a` and plays m4a / WebM / Ogg Opus; Firefox records Opus only (Ogg or WebM) and plays
  all three; Safari records AAC `.m4a` and plays m4a and WebM Opus. **The contract problem:** a Firefox
  voice message is Opus, which `AVAudioPlayer` on iOS and the desktop JVM cannot play
  (`AudioFailure.Unsupported`); Android plays it. stapel-cdn stores audio as uploaded (no transcode), so
  only a server-side transcode to AAC closes it.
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
  `DeniedPermanently`, misconfigured → `Unsupported`, unknown → `CanAsk`: the request on the
  person's tap settles it). `PlatformAudio(…, permissions: SystemPermissions, …)` and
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
- **Playing without recording:** the players share a module with the recorder but nothing else: they ask for no
  permission and open no microphone (`AndroidAudioTest`). An app that never records binds the same `audioModule(…)`,
  offers no recording (the chat: `ChatBrick(sendVoice = false)`) and drops the permission this artifact's manifest
  brings, in its own `AndroidManifest.xml`:

  ```xml
  <manifest xmlns:android="http://schemas.android.com/apk/res/android"
      xmlns:tools="http://schemas.android.com/tools">
      <uses-permission android:name="android.permission.RECORD_AUDIO" tools:node="remove" />
  ```

  The recorder then answers `MicPermission.Unsupported` and shows no prompt. The declaration stays here, not in the
  app's hands: moved out, every app that records would lose its microphone with an update, without a build error.
  iOS: nothing prompts either, but the microphone kind is still linked (stapel-permissions-microphone), so
  `NSMicrophoneUsageDescription` stays in the Info.plist: `checkIosPermissionKeys` and the App Store's static check
  ask for it. Desktop and browser: nothing to do.
- **iOS floor 15.0:** every symbol this module imports from AVFAudio (`AVAudioSession`, `AVAudioRecorder`,
  `AVAudioPlayer`, the category / mode / notification / key constants, `setCategory:mode:options:error:`,
  `setActive:withOptions:error:`) exists since iOS 10 or earlier; the test binary's AVFAudio imports were
  listed with `nm -m` and contain nothing newer. AVFAudio as its own framework exists from iOS 14.5.
- **Downloads (`HttpAudioFetcher`):** one GET through stapel-network's `HttpTransport` (no cookies, no
  automatic redirects); `Authorization: Bearer` only for `AudioAuth.origins` (`CredentialOrigins`: exact
  scheme, host and port), one
  refresh and retry on a 401; up to 3 redirects followed by hand, the token going along only while
  every hop stays on the first URL's origin (a CDN redirect gets none, and none after it;
  `AudioCredentialOriginTest`); in a browser `fetch` follows them (`WireRequest.browserFollowsRedirects`), a storage on
  another origin must answer CORS (`*` when the API is not on the page's origin: the request then says `Origin: null`), and it
  receives no cookie and, in current browsers, no bearer (`BrowserAudioTest`; older browsers: `stapel-network`'s MODULE.md); bodies over 25 MiB refused (`TooLarge`); stored atomically as
  `<fnv1a64(url)>.<ext>` (extension from the media type, else the URL) and served from the cache after.
  `clear()` deletes the cache; `audioModule()` calls it whenever a session ends (`LogoutHook` "audio.downloads"; not for an
  `AudioFetcher` of the app's own). A download under way then is not kept, and what could not be deleted goes before the next `fetch`.
  Without the module, call it yourself. An app that is closed before the hook ran keeps its downloads until the next session ends.
- **Files:** recordings — Android `noBackupFilesDir/stapel-audio`, iOS `Library/Application Support/stapel-audio`,
  desktop `<tmp>/stapel-audio/recordings`; the caller deletes a recording after upload
  (`RecordedAudio.delete()`). Downloads — Android `cacheDir/stapel-audio`, iOS `Library/Caches/stapel-audio`,
  desktop `<tmp>/stapel-audio/downloads`. Recordings are in `stapel-runtime`'s device-only directory (Android, iOS): the
  root is excluded from backups when `audioStorages(…)` first resolves it in a process (not at app start), and with it
  every account's folder, recordings made before included
  (`IosAudioTest`; [docs/device-storage.md](../../docs/device-storage.md)).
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
