# stapel-permissions-bluetooth

Bluetooth as a permission kind: `PermissionKind.Bluetooth`, with its handler on every platform, for
[stapel-permissions-platform](../stapel-permissions-platform/README.md). Depend on it when the app asks for
Bluetooth; on iOS it is the only artifact that links **CoreBluetooth**.

```kotlin
// build.gradle.kts: implementation("io.github.usestapel:stapel-permissions-bluetooth:<version>")
import stapel.permissions.bluetooth.Bluetooth

val scenario = PermissionScenario("app.bluetooth", PermissionKind.Bluetooth, ScenarioPurpose.Essential)
if (permissions.request(scenario).granted) { /* … */ }
```

Nothing to register: `permissionsModule()` answers the kind through its own handler.
