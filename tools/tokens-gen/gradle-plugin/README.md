# stapel-tokens-gradle-plugin

Turns an app's `stapel.theme.json` (the same file the web app uses) into a `StapelTokens` value at
build time with the Kotlin port of the §68 resolver. No Node.

Plugin id: `io.github.usestapel.tokens` (group provisional until the first publish; version = the train).

```kotlin
plugins { id("io.github.usestapel.tokens") }

stapelTokens {
    theme.set(layout.projectDirectory.file("../stapel.theme.json"))   // not named: ./stapel.theme.json if it exists
    packageName.set("shop.theme")
    objectName.set("AppTokens")
}
// StapelMaterialTheme(tokens = AppTokens) { … }
```

A theme the app names must exist when the tasks run; otherwise they fail, they never fall back to the library's
default theme. When a task of the build writes the file, set the theme from its output, which also makes it run first:
`theme.set(writeTheme.flatMap { it.themeFile })`. Only an app that names no theme and has no `./stapel.theme.json` gets
the default.

`generateStapelTokens` writes `build/generated/stapelTokens` (part of `commonMain`, not committed);
`checkStapelTokens` (part of `check`) fails on a theme with contrast or reference errors.
