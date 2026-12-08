# stapel-permissions-camera

The camera as a permission kind: `PermissionKind.Camera`, with its handler on every platform, for
[stapel-permissions-platform](../stapel-permissions-platform/README.md). Depend on it when the app asks for
the camera; on iOS it is the only artifact that links **AVFoundation**.

```kotlin
// build.gradle.kts: implementation("io.github.usestapel:stapel-permissions-camera:<version>")
import stapel.permissions.camera.Camera

val scenario = PermissionScenario("app.camera", PermissionKind.Camera, ScenarioPurpose.Essential)
if (permissions.request(scenario).granted) { /* … */ }
```

Nothing to register: `permissionsModule()` answers the kind through its own handler.
