# stapel-permissions-motion

Motion and fitness activity as a permission kind: `PermissionKind.Motion`, with its handler on every platform, for
[stapel-permissions-platform](../stapel-permissions-platform/README.md). Depend on it when the app asks for
motion and fitness activity; on iOS it is the only artifact that links **CoreMotion**.

```kotlin
// build.gradle.kts: implementation("io.github.usestapel:stapel-permissions-motion:<version>")
import stapel.permissions.motion.Motion

val scenario = PermissionScenario("app.motion", PermissionKind.Motion, ScenarioPurpose.Essential)
if (permissions.request(scenario).granted) { /* … */ }
```

Nothing to register: `permissionsModule()` answers the kind through its own handler.
