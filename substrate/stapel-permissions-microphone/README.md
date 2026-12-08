# stapel-permissions-microphone

The microphone as a permission kind: `PermissionKind.Microphone`, with its handler on every platform, for
[stapel-permissions-platform](../stapel-permissions-platform/README.md). Depend on it when the app asks for
the microphone; on iOS it is the only artifact that links **AVFAudio**.

```kotlin
// build.gradle.kts: implementation("io.github.usestapel:stapel-permissions-microphone:<version>")
import stapel.permissions.microphone.Microphone

val scenario = PermissionScenario("app.microphone", PermissionKind.Microphone, ScenarioPurpose.Essential)
if (permissions.request(scenario).granted) { /* … */ }
```

Nothing to register: `permissionsModule()` answers the kind through its own handler.
