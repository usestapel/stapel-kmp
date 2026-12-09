---
level: minor
modules: [stapel-web-gradle-plugin, stapel-catalog]
---
An app's web build: the `io.github.usestapel.web` Gradle plugin and the playwright-core pin.

- New `stapel-web-gradle-plugin` (`io.github.usestapel.web`, `libs.plugins.stapel.web`): an app's
  `wasmJsBrowserTest` fails up front with the fix when `CHROME_BIN` is unset or not an executable (the rule
  of the library conventions), instead of Gradle's "did not discover any tests". `kmp-registry.json` names
  it in a `web` block for the scaffold.
- `stapel-catalog` carries `versions.playwright-core` (the version the web smokes drive Chrome with), so an
  app's `webApp` declares `devNpm("playwright-core", libs.versions.playwright.core.get())` instead of a literal.
