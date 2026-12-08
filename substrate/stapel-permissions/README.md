# stapel-permissions

One layer for every runtime permission (notifications, microphone, camera, photos, location,
contacts, calendar, Bluetooth, motion, tracking, and kinds an app declares itself). Before the
system dialog the app shows its own prompt — rationale, icon, two buttons — and after a refusal a
prompt that leads to the settings, with per-scenario cooldowns and a soft → destructive evolution.
Pure Kotlin: no Compose, no platform code. `stapel-permissions-platform` asks the systems,
`stapel-permissions-ui` draws the prompt.

Coordinates: `io.github.usestapel:stapel-permissions` (all targets).

```kotlin
// A predefined kind comes from its artifact (stapel-permissions-microphone, -notifications, …).
import stapel.permissions.microphone.Microphone
import stapel.permissions.notifications.Notifications

// Declare an entry point once.
val voice = PermissionScenario("chat.voice", PermissionKind.Microphone, ScenarioPurpose.Essential)
val afterMessage = PermissionScenario("notify.message_sent", PermissionKind.Notifications, ScenarioPurpose.Opportunistic)

// A feature: one line before it uses the permission.
if (permissions.request(voice).granted) recorder.start()

// After an event: a nudge (never waits behind another prompt, its own 24 h cooldowns).
scope.launch { permissions.nudge(afterMessage) }

// The app root (stapel-permissions-ui): StapelPermissionsHost(permissions)
```

See [MODULE.md](MODULE.md) for the decision table, the seams and what is proven where.
