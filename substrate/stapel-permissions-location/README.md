# stapel-permissions-location

Location as a permission kind: `PermissionKind.LocationWhenInUse`, `PermissionKind.LocationAlways`, with its handler on every platform, for
[stapel-permissions-platform](../stapel-permissions-platform/README.md). Depend on it when the app asks for
location; on iOS it is the only artifact that links **CoreLocation**.

```kotlin
// build.gradle.kts: implementation("io.github.usestapel:stapel-permissions-location:<version>")
import stapel.permissions.location.LocationWhenInUse
import stapel.permissions.location.LocationAlways

val scenario = PermissionScenario("app.location", PermissionKind.LocationWhenInUse, ScenarioPurpose.Essential)
if (permissions.request(scenario).granted) { /* … */ }
```

Nothing to register: `permissionsModule()` answers the kind through its own handler.
