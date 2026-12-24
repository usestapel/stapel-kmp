# showcase/web

The Stapel showcase gallery (`:showcase:gallery`, every story catalogue of the repository) as a web app:
Kotlin/Wasm with Compose drawing into a `<canvas>` (`ComposeViewport`). Unpublished.

| Command | What |
|---|---|
| `./gradlew :showcase:web:wasmJsBrowserDevelopmentRun` | dev server with the development build |
| `./gradlew :showcase:web:wasmJsBrowserDistribution` | production build in `build/dist/wasmJs/productionExecutable` (binaryen-optimised) |
| `./gradlew :showcase:web:checkWebSize` | the production build against `web-size-budget.properties` |
| `./gradlew :showcase:web:webSmoke` | headless Chrome (`CHROME_BIN`) over the production build: `scripts/smoke.mjs` |

The address fragment is the page's route (`index.html#/s/ui/button?skin=Foundation`, `#/c/auth`):
opened at start, rewritten on every navigation, and back / forward / reload behave like any site
(`stapel-navigation-compose`'s `WebHistory`, hash mode).
`globalThis.stapelShowcase = { stories, catalogs }` tells a test what the gallery discovered.

## The page and the browser check

The page is `templates/web-app` (copied into the build; only the title changes): `index.html` loads
`browser-check.js` first, which loads `app.js` only when the browser qualifies and otherwise shows the
static page inside `#stapel-unsupported` in the browser's language (English and Russian built in; an app
adds or overrides texts with `globalThis.stapelBrowserTexts`). Any Kotlin/Wasm Compose app can take the
two files as they are.

The check validates three minimal WebAssembly modules and asks for a WebGL 2 context; it reads no user
agent string:

| Requirement | Probe | First browsers that pass |
|---|---|---|
| `wasm-gc` | a struct type and `struct.new` (final GC encoding) | Chrome / Edge 119, Firefox 120, Safari 18.2 |
| `wasm-exceptions` | a tag and `try`/`catch` (`data-exceptions="legacy"`, what Kotlin 2.4 emits by default and this build uses) or `try_table` (`"new"`, `-Xwasm-use-new-exception-proposal`) | legacy: Chrome 95, Firefox 100, Safari 15.2 |
| `webgl2` | `canvas.getContext('webgl2')` | everywhere WebGL 2 is not disabled or blocklisted |

The floor is therefore WasmGC: Chrome / Edge 119, Firefox 120, Safari 18.2 (Kotlin's own table).

## Size and load

Measured 2026-12-09 on Kotlin 2.4.21, Compose Multiplatform 1.12.2, binaryen 130 (macOS, Apple silicon),
bytes; gzip level 9, brotli quality 11:

| Build | File | Raw | gzip | brotli |
|---|---|---:|---:|---:|
| production | app `.wasm` (after binaryen; 20 345 358 before) | 7 109 480 | 2 090 410 | 1 520 856 |
| production | Skiko `.wasm` | 8 648 883 | 3 327 337 | 2 624 012 |
| production | `app.js` (Kotlin + Skiko glue, webpack) | 1 266 212 | 136 153 | 106 786 |
| production | page + `browser-check.js` | 6 496 | 2 783 | 2 166 |
| production | **total** | **17 031 071** | **5 556 683** | **4 253 820** |
| development | **total** (app `.wasm` 30 445 786) | 43 544 465 | 10 972 614 | 7 793 190 |

`composeResources` (icons, fonts of the stories) add 232 KB, fetched when first drawn.
`checkWebSize` holds the production `.wasm` and `.js` to `web-size-budget.properties`: the showcase without
domain bricks plus a cap per brick (docs/gates.md, "The web size budget").

Cold load, headless Chromium 131 (Playwright headless shell, SwiftShader WebGL), a fresh browser context
per load (empty cache), served from `127.0.0.1` without throttling: navigation start to the first drawn
frame of the gallery (canvas present, two animation frames later) took 282–460 ms over six loads
(`webSmoke` writes its own numbers to `build/reports/web-smoke/results.json`). A real network adds the
transfer of about 4.3 MB brotli (5.6 MB gzip) before that; there is no measurement over a throttled
link yet.

## What is not proven

Only one headless Chromium runs (WebGL on SwiftShader, no GPU). Firefox, Safari, mobile browsers,
touch input, a real GPU, high-DPI screens and slow networks are not exercised; the browser check admits
any browser with the features, tested or not.
