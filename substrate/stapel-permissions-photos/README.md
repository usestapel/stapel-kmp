# stapel-permissions-photos

The photo library as a permission kind: `PermissionKind.PhotosRead`, `PermissionKind.PhotosAdd`, with its handler on every platform, for
[stapel-permissions-platform](../stapel-permissions-platform/README.md). Depend on it when the app asks for
the photo library; on iOS it is the only artifact that links **Photos**.

```kotlin
// build.gradle.kts: implementation("io.github.usestapel:stapel-permissions-photos:<version>")
import stapel.permissions.photos.PhotosRead
import stapel.permissions.photos.PhotosAdd

val scenario = PermissionScenario("app.photos", PermissionKind.PhotosRead, ScenarioPurpose.Essential)
if (permissions.request(scenario).granted) { /* … */ }
```

Nothing to register: `permissionsModule()` answers the kind through its own handler.
