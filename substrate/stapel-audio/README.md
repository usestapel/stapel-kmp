# stapel-audio

The audio seam a voice-message UI compiles against: record, cancel or finish a voice message, upload
the file, and play voice messages back with one player sounding at a time. Pure Kotlin, no Compose, no
platform media code — `stapel-audio-platform` records and plays on Android, iOS and the desktop JVM.
An app without the platform module gets `AudioRecorder.None` / `AudioPlayers.None` (`available` is
false: do not offer the voice button).

Coordinates: `io.github.usestapel:stapel-audio` (all targets).

```kotlin
// Composer: hold to record.
when (recorder.permission()) {                       // Granted | CanAsk | DeniedPermanently | Unsupported
    MicPermission.CanAsk -> recorder.requestPermission()
    MicPermission.DeniedPermanently -> openAppSettings() // the app's own call
    else -> Unit
}
val recording = (recorder.start() as? StartOutcome.Started)?.recording ?: return
recording.state.collect { (it as? RecordingState.Running)?.let { r -> meter(r.elapsed, r.level) } }
recording.cancel()                                   // slide to cancel: the file is deleted
when (val outcome = recording.stop()) {              // release: Recorded | TooShort (< 300 ms) | Failed
    is RecordingOutcome.Recorded -> uploader.upload(MediaPurpose("voice"), outcome.audio.asFilePart(), null)
    else -> Unit
}

// Bubble: one player per bubble.
val player = players.create()
player.play(AudioSource.Url(message.url))            // Loading → Playing(position, duration) → Ended
player.setSpeed(player.speed.value.next())           // 1× → 1.5× → 2×
val bars = waveformOf(audio.levels, buckets = 48)     // 0..1, the loudest bar is 1
```
