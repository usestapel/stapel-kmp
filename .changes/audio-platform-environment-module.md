---
level: minor
modules: [stapel-audio-platform]
---
Audio: `environmentAudioModule(authModules, baseUrlModule, config)` binds the platform audio with the
authenticated hosts and the base URL for host-relative URLs read from the bound `StapelEnvironment` when the
audio is first injected, so an app with a runtime-chosen environment no longer hand-wires `PlatformAudio`,
`HttpAudioFetcher`, `AudioRecorder`, `AudioPlayers` and `AudioStorage`. `audioModule(authHosts, config, baseUrl)`
is unchanged. The module now depends on `stapel-config` directly.
