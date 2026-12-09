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
- **Installable web app (`stapelPwa`, off by default).**

  ```kotlin
  stapelPwa {
      enabled = true
      name = "Shop"
      themeColor = "#0F63A3"       // the app's own colours, required
      backgroundColor = "#FFFFFF"
      // icon = file("icon.png")   // square, at least 512 px; without it an icon is drawn from the name
  }
  ```

  `wasmJsBrowserDistribution` then also writes `manifest.webmanifest` (standalone, relative scope, 192/512
  and maskable icons), `icons/`, `offline.html`, `pwa.js` and `sw.js`, and links them from `index.html`. The
  worker precaches the whole build into a cache named by the hash of its files, so every new build is a
  new worker that waits until the app applies it (`stapel-pwa`'s `StapelPwa.applyUpdate()`); navigations
  fall back to the offline page; push messages are shown and a click opens their same-origin `data.url`.
  `pwa.js` keeps Chromium's install prompt and exposes the state `stapel-pwa` reads.
