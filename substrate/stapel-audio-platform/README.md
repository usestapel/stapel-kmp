# stapel-audio-platform

The platform half of `stapel-audio`: voice recording and playback with the frameworks each platform
ships — no media library, no Compose.

| | Records | Plays | Speed | Session / focus |
|---|---|---|---|---|
| Android (minSdk 24) | `MediaRecorder`: AAC in MPEG-4 (`.m4a`), 44.1 kHz mono, 96 kbps | `MediaPlayer` (m4a, wav, mp3, ogg, …) | `PlaybackParams` | audio focus, `ACTION_AUDIO_BECOMING_NOISY` |
| iOS (15.0+) | `AVAudioRecorder`: AAC (`.m4a`), 44.1 kHz mono, 96 kbps | `AVAudioPlayer` (m4a, wav, mp3, …) | `rate` | `AVAudioSession` categories, interruptions, route changes |
| Desktop JVM | `javax.sound.sampled`: 16-bit PCM WAV (`.wav`), 44.1 kHz mono — about 8× larger than AAC | WAV / AIFF / AU through a `Clip`; **`.m4a` fails with `Unsupported`** | 1× only | none |

Remote files are downloaded once into a cache through stapel-network's `HttpTransport`, with the
session's bearer token only for the app's own hosts.

Coordinates: `io.github.usestapel:stapel-audio-platform` (all targets).

```kotlin
stapelApp(platform) {
    bricks(ChatBrick())
    modules(environmentAudioModule(authModules = setOf("cdn")))   // hosts and base URL from the bound StapelEnvironment
}
val recorder = koin.get<AudioRecorder>()   // or PlatformAudio(platform, lifecycle, clock, ids, dispatchers).recorder
val players = koin.get<AudioPlayers>()
```

What the app adds:

- **Android:** nothing to bind. The artifact's manifest merges `android.permission.RECORD_AUDIO` and a
  transparent permission activity; `requestPermission()` shows the prompt from the activity on screen.
  `PlatformContext(application)` must be the one passed to `runtimeModule`. An app that only plays removes the
  permission with one manifest line ([MODULE.md](MODULE.md), "Playing without recording").
- **iOS:** `NSMicrophoneUsageDescription` in the app's Info.plist (iOS terminates an app that asks for
  the microphone without it). No background mode is needed (a recording ends when the app leaves the
  foreground); add `UIBackgroundModes: audio` only if the app wants playback to continue in the background.
- **Desktop:** nothing; macOS asks for microphone access for the hosting app (the terminal, the IDE or
  the packaged app) and records silence until it is granted.

The microphone permission is `stapel-permissions`' (one prompt mechanism for the app): with
`permissionsModule()` bound, `audioModule()` shares it; a feature asks through the layer
(`permissions.request(PermissionScenario("chat.voice", PermissionKind.Microphone, ScenarioPurpose.Essential))`,
`PermissionKind.Microphone` from `stapel-permissions-microphone`: a feature that names the kind depends on it) before
`recorder.start()`.
