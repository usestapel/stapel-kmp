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
- **PWA (`stapelPwa`):** the generator lives in `src/pwa/kotlin`, which build-logic also compiles, so the
  repository's own web apps (`stapel.web-app`: showcase/web) and an app using this plugin get the same files.
  It runs as a `doLast` of `wasmJsBrowserDistribution` (its configuration and icon are inputs of that task)
  and never on the development server. The worker is not registered for a browser the page's check turned
  away. The cache name is the first 16 hex digits of SHA-256 over every precached path and its bytes
  (`PwaTest`); source maps and licences are not precached. A dismissed or absent install prompt leaves
  `install` at `unsupported` until the browser offers again.
- **What it cannot see:** Safari's and Firefox's handling (not run), a real install, iOS's home-screen web
  app; the Playwright checks (the sample's `pwa-check.mjs`, the showcase smoke) run headless Chromium.
