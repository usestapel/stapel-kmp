# stapel-permissions-notifications

Notifications as a permission kind: `PermissionKind.Notifications`, `PermissionKind.NotificationsProvisional`, with its handler on every platform, for
[stapel-permissions-platform](../stapel-permissions-platform/README.md). Depend on it when the app asks for
notifications; on iOS it is the only artifact that links **UserNotifications**.

```kotlin
// build.gradle.kts: implementation("io.github.usestapel:stapel-permissions-notifications:<version>")
import stapel.permissions.notifications.Notifications
import stapel.permissions.notifications.NotificationsProvisional

val scenario = PermissionScenario("app.notifications", PermissionKind.Notifications, ScenarioPurpose.Essential)
if (permissions.request(scenario).granted) { /* … */ }
```

Nothing to register: `permissionsModule()` answers the kind through its own handler.
