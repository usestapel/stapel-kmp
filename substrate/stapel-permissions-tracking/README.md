# stapel-permissions-tracking

Cross-app tracking as a permission kind: `PermissionKind.Tracking`, with its handler on every platform, for
[stapel-permissions-platform](../stapel-permissions-platform/README.md). Depend on it when the app asks for
cross-app tracking; on iOS it is the only artifact that links **AppTrackingTransparency**.

```kotlin
// build.gradle.kts: implementation("io.github.usestapel:stapel-permissions-tracking:<version>")
import stapel.permissions.tracking.Tracking

val scenario = PermissionScenario("app.tracking", PermissionKind.Tracking, ScenarioPurpose.Essential)
if (permissions.request(scenario).granted) { /* … */ }
```

Nothing to register: `permissionsModule()` answers the kind through its own handler.
