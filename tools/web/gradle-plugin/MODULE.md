# stapel-web-gradle-plugin — module notes

- **Guard:** a `doFirst("requireChrome")` action on every `KotlinJsTest` whose name ends in `BrowserTest`
  (Node test tasks need no browser), applied once the Kotlin multiplatform plugin is. The sentence is the
  one `build-logic`'s `requireChromeForBrowserTests` gives the libraries.
- **Kotlin Gradle plugin:** `compileOnly`; the app's own Kotlin plugin is the one at run time (the plugin
  touches `KotlinJsTest` only after `org.jetbrains.kotlin.multiplatform` is applied).
- **Tests:** TestKit with the Kotlin Gradle plugin injected next to this one; the fixture runs the guard
  action itself, so neither a compilation nor a Node download is needed.
- **What it cannot see:** whether the binary is a Chrome at all, or new enough (119+ for WasmGC); Karma
  reports that when it starts it.
