# stapel-permissions-contacts

Contacts as a permission kind: `PermissionKind.Contacts`, with its handler on every platform, for
[stapel-permissions-platform](../stapel-permissions-platform/README.md). Depend on it when the app asks for
contacts; on iOS it is the only artifact that links **Contacts**.

```kotlin
// build.gradle.kts: implementation("io.github.usestapel:stapel-permissions-contacts:<version>")
import stapel.permissions.contacts.Contacts

val scenario = PermissionScenario("app.contacts", PermissionKind.Contacts, ScenarioPurpose.Essential)
if (permissions.request(scenario).granted) { /* … */ }
```

Nothing to register: `permissionsModule()` answers the kind through its own handler.
