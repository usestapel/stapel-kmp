# stapel-ios-permissions-gradle-plugin

Fails an iOS app's build when a `stapel-permissions-<kind>` artifact on an iOS target's dependency graph
needs an `Info.plist` usage-description key the app does not declare (iOS would answer `Misconfigured` at
run time and never show the prompt).

Plugin id: `io.github.usestapel.ios-permissions` (version = the train).

```kotlin
plugins { id("io.github.usestapel.ios-permissions") }

stapelIosPermissions {
    infoPlist.set(rootProject.layout.projectDirectory.file("iosApp/iosApp/Info.plist"))   // default
}
```

`checkIosPermissionKeys` is part of `check` and runs before every iOS link task and
`embedAndSignAppleFrameworkForXcode`:

```
checkIosPermissionKeys: …/Info.plist lacks usage-description keys (iOS answers Misconfigured, never a prompt):
  - stapel-permissions-microphone needs NSMicrophoneUsageDescription
```
