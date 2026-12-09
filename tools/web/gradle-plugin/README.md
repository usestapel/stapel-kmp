# stapel-web-gradle-plugin

What an app's Kotlin/Wasm web build gets from Stapel.

Plugin id: `io.github.usestapel.web` (version = the train; `libs.plugins.stapel.web` in `stapel-catalog`).

```kotlin
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.stapel.web)
}
```

- **Browser-test guard.** Every browser test task (`wasmJsBrowserTest`) fails before it starts when
  `CHROME_BIN` is unset or not an executable, naming the fix — the rule every stapel-kmp library follows.
  Without it Karma cannot start a browser and Gradle reports "did not discover any tests".
