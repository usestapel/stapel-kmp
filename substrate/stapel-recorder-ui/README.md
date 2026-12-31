# stapel-recorder-ui

The recording screen over `stapel-recorder`: "Recording is not available yet" with the app's own action, and every
state of a session, in en, ru and es. See [MODULE.md](MODULE.md).

Coordinates: `io.github.usestapel:stapel-recorder-ui` (provisional group).

```kotlin
StapelRecorderScreen(UnavailableRecorder, account, fallback = ButtonSpec("Upload a file", ::upload, event = AppEvents.Upload))
```
