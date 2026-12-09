---
level: minor
modules: [stapel-config, stapel-runtime, stapel-network, stapel-session, stapel-analytics, stapel-realtime, stapel-image-codec, stapel-ui, stapel-permissions-platform, stapel-permissions-bluetooth, stapel-permissions-calendar, stapel-permissions-camera, stapel-permissions-contacts, stapel-permissions-location, stapel-permissions-microphone, stapel-permissions-motion, stapel-permissions-notifications, stapel-permissions-photos, stapel-permissions-tracking]
---
Kotlin/Wasm in the browser (`wasmJs`).

- Every Kotlin multiplatform module publishes a `wasmJs` klib, except the ones listed with a reason in
  `gradle/wasm-opt-out.properties` (Room cache, audio, push and the vendor analytics adapters);
  `checkWasmTargets` keeps the list honest. `kmp-registry.json` says per artifact `wasmJs: true|false`
  and, when false, why (`wasmJsGap`).
- `ClientPlatform.Web` (ABI addition). runtime: locale and time zone of the browser, lifecycle from
  `visibilitychange`, connectivity from `online`/`offline`, logger to the console, locale preference in
  `localStorage`. network: the Fetch engine with `credentials: "omit"` (no cookie sent or stored);
  certificate pins are refused. analytics: storage in `localStorage`. ui: input kind from
  `(pointer: coarse)` and reduce motion from `prefers-reduced-motion`, both followed live; a 44 px touch
  floor; the theme sets the document's `color-scheme`. permissions: notifications, camera, microphone and
  geolocation through the Permissions API and real prompts (the rules of `@stapel/permissions-react`);
  other kinds answer `Unsupported`; photos `NotNeeded`; settings cannot be opened from a page.
- Not on the web yet, said as data: session tokens (the vault refuses writes), realtime (every open fails
  with the reason: a page cannot send the `Authorization` header on a WebSocket), image transcoding (every
  picture is kept as it is with `KeepReason.Undecodable`).
- Build: `wasmJsBrowserTest` runs in `stapelCheckFast` in a headless Chrome named by `CHROME_BIN`
  (`scripts/env.sh` finds a Playwright-installed one); Node, Yarn and binaryen resolve from the
  repositories in `settings.gradle.kts`; `kotlin-js-store/wasm/yarn.lock` is committed and a drift fails.
- `templates/web-app`: the page and `browser-check.js` for a Kotlin/Wasm Compose app (WasmGC, the
  exception-handling encoding and WebGL 2 probed before anything is fetched; a static, localised page
  otherwise). `showcase/web`: the gallery as a web app with a size budget and a headless smoke.
- Build fix: a module added under `tools/` or `showcase/` no longer reuses a cached configuration that
  lacks it (the staging publish shipped a version catalog without a new Gradle plugin's alias). Module
  discovery in `settings.gradle.kts` lists directories itself instead of through `walkTopDown()`, whose
  reads the configuration cache does not record.
