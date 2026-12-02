---
level: minor
modules: [stapel-audio, stapel-audio-platform]
---
Audio: `stapel-audio`, the pure seam for voice messages — `AudioRecorder` (permission as data:
granted / can ask / denied permanently; a running recording with elapsed time and a 100 ms level stream
into a bounded trace; too short under 300 ms; cancel deletes the file; an interruption — focus lost, a
call, the app going to the background — finishes and keeps the recording), `AudioPlayers` / `AudioPlayer`
(idle / loading / playing / paused / ended / failed, seek, 1× / 1.5× / 2×, one sounding player at a time,
the session released when idle), `waveformOf` / `waveformOfPcm16`, `None` defaults and the engine SPI;
and `stapel-audio-platform`, the framework implementations — Android `MediaRecorder` (AAC/.m4a, 44.1 kHz
mono, 96 kbps) + `MediaPlayer` + audio focus + a permission activity, iOS `AVAudioRecorder` (AAC/.m4a) +
`AVAudioPlayer` + `AVAudioSession` categories and interruptions, desktop `javax.sound.sampled` (WAV
recording, WAV playback; `.m4a` is unsupported there) — URLs downloaded through stapel-network's
`HttpTransport` with the bearer only for the app's own hosts, and the Koin factory `audioModule()`.
