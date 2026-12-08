# stapel-permissions-calendar

Calendar events as a permission kind: `PermissionKind.Calendar`, with its handler on every platform, for
[stapel-permissions-platform](../stapel-permissions-platform/README.md). Depend on it when the app asks for
calendar events; on iOS it is the only artifact that links **EventKit**.

```kotlin
// build.gradle.kts: implementation("io.github.usestapel:stapel-permissions-calendar:<version>")
import stapel.permissions.calendar.Calendar

val scenario = PermissionScenario("app.calendar", PermissionKind.Calendar, ScenarioPurpose.Essential)
if (permissions.request(scenario).granted) { /* … */ }
```

Nothing to register: `permissionsModule()` answers the kind through its own handler.
