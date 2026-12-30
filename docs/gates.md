# Gates and how to run them locally

"Green" in stapel-kmp means the gates below passed on the commit, not that
someone says so. Every gate has an inversion test (a fixture that breaks its
rule and must fail) in `build-logic/convention/src/functionalTest`.

## Two gates

1. **Automatic** — the Linux jobs of `.github/workflows/ci.yml`, summed up by
   `ci-ok`, on every pull request and push to `main`. It compiles the Apple
   klibs but runs nothing that needs Xcode.
2. **Apple-target** — `scripts/ios-gate.sh`, local, on a Mac. Run it before
   every push to `main` that touches Apple-relevant paths, before merging a pull
   request that does, and before every release. A green `ci-ok` says nothing
   about these checks.

It does not run Dokka: run `scripts/docs-changed.sh` beside it, the `docs` job's
check for the modules changed against `origin/main` (`--base <rev>` for another
base, `--list` to see the tasks, other arguments go to Gradle).

The gate writes a receipt, `.gates/ios/<tree hash>.txt` (git-ignored), only when
every step ran and the tree was clean, at the same commit, both at the start and at
the end of the run (it does not watch in between). It names each skipped step with
the reason and counts them (`skipped: <n>`), and the summary says
`PASS with <n> skipped`: a receipt does not by itself say that every check ran.
The summary goes into the push note. Only `sample-oldest-ios` may skip. The
sample steps test only against backend stands the gate starts: it refuses to
start (exit 2) while one of them is already running. A receipt is a record of a
run on this machine, not proof against forgery: it is a plain text file.

**The proof a push carries.** CI cannot see a receipt, so a push to `main` that
changes Apple-relevant paths carries one line in a commit message:

```
Apple-Gate: <tree hash> pass skipped=<n>
```

`scripts/ios-gate.sh --trailer` prints it from the receipt of `HEAD`'s tree. A
commit message is not part of the tree, so adding it does not move the hash:

```sh
git commit --allow-empty -m 'chore: Apple-target gate passed' --trailer "$(scripts/ios-gate.sh --trailer)"
```

It counts when the hash is the tree of the pushed tip and the line is on the tip
or on one of its parents, so a line left over from another tree proves nothing,
and in a push of several commits only the tip matters. A pull request merged on
GitHub is covered when its head commit carries the line and the branch contains
`main` (the merge commit then has the head's tree); otherwise put the line for
the merged tree in the merge message, after running the gate on that tree. The
line is the committer's statement, not a signature.

Two places check it, both through `scripts/apple-proof.sh`:

- `.githooks/pre-push`, on a push to `main`: the line and the receipt of the
  pushed tree. It is a local check: it runs only in a clone where
  `scripts/setup-hooks.sh` was run (once per clone), and `git push --no-verify`
  skips it.
- CI job `apple-gate`, on a push to `main`: the line only. It verifies that the
  typed line names the pushed tree, not that the gate ran. It is what sees a merge made
  on GitHub. It turns that commit's run red after the fact, it cannot stop the
  merge. It is not part of `ci-ok`, the required pull request check, so pull
  requests (forks included) are not asked for a proof. It judges the pushed range
  only: a later push that changes nothing Apple-relevant is green even when the
  red one was never proven.

**A red `main`.** On a push to `main` the same hook asks GitHub (`gh`, at most 5 s)
for the last completed `ci` run on `main`, prints its verdict and refuses the push
when it is red. The push that repairs it names the run in the message of one of its
commits, `Ci-Repair: <run id>`; the line answers for that run only. When the verdict
is not known (no `gh`, no network, no permission, a cancelled run, a late answer) the
hook says so in one line and the push goes on. A run still going is not looked at.
Rule: `scripts/ci-main.sh`.

Apple-relevant is every path **except**: `*.md`, `docs/`, `.changes/`,
`LICENSE`, `.editorconfig`, `.gitignore`, `.github/`, `.githooks/`, `scripts/`
(but `scripts/ios-gate.sh` is relevant); source sets `src/jvm*`, `src/android*`,
`src/wasmJs*` and ABI dumps `api/jvm`, `api/android`; the sample's `androidApp`,
`desktopApp`, `webApp`; `templates/web-app/`, `showcase/web/`, `tools/web/`,
`kotlin-js-store/`; `gradle/karma.config.d/`, `gradle/wasm-opt-out.properties`,
`gradle/wasm-ready.txt`. So common and Apple source sets, `ios-bridges/`,
`build-logic/`, Gradle files, the sample's `iosApp` and the screenshot baselines
all count. The list is `relevant` in `scripts/apple-proof.sh`.

| `ios-gate.sh` step | Runs |
|---|---|
| `publish-staging` | `publishAllPublicationsToStagingRepository` into an emptied `build/staging-repo` |
| `ios-tests` | `iosSimulatorArm64Test --continue` |
| `ios-floor` | `checkIosBinaries` |
| `consumer-ios` | `-p consumer-smoke iosSimulatorArm64Test` |
| `ios-bridges` | the `Shared` XCFramework from the staging repo, then `xcodebuild` of `ios-bridges` |
| `sample-ios` | both stands, the sample's iOS tests with the walks, its framework, `ios-smoke.sh --uitest` and `--push`, `checkIosBinaries` on the app |
| `sample-oldest-ios` | the sign-in walk and XCUITest suite on the oldest installed runtime when it is iOS 17.x or older; otherwise `SKIP` (`install the iOS 17 runtime`, in the receipt) |
| `screenshots` | `:showcase:gallery:verifyScreenshots` |

`--list`, `--only <step>` (no receipt), `--keep-going` (run past failures). The
same jobs can be started by hand in `.github/workflows/ios.yml`.

## One build at a time on a shared machine

On a machine shared by several checkouts or agents, every Gradle, `xcodebuild` and
simulator run takes one machine-wide lock:

```sh
lockf -k /tmp/stapel-gradle.lock ./gradlew stapelCheckFast
```

The wait blocks without a timeout. Hold the lock only while the build runs, keep the
`-k` flag, and never delete the lock file. A private lock may be taken inside this one,
never instead of it. Do not stop other checkouts' daemons (`./gradlew --stop`, killing
`java`).

Run `scripts/ios-gate.sh` under the same lock: it is what keeps other simulator runs
away. Beside other work, it refuses to start (exit 2, naming the processes) only when a Gradle
wrapper client works in its own checkout (the wrapper jar, the working directory or
`-p` / `--project-dir` lies in it, or the working directory cannot be read) or when
another `ios-gate.sh` is running, since two gates share simulators and stand ports. A
gate still queued for the lock does not count, and neither does a Gradle build of
another checkout.

## Lifecycle tasks

| Command | Runs | Where |
|---|---|---|
| `./gradlew stapelCheckFast` | jvm tests, Android host tests, `wasmJsBrowserTest` (headless Chrome, `CHROME_BIN`), every `check*` gate, `checkKotlinAbi`, `stapelGenerateCheck` | any OS (CI: Linux) |
| `./gradlew stapelCheckWeb` | the browser part of `stapelCheckFast`: `wasmJsBrowserTest` and a web app's `checkWebSize` / `webSmoke`. CI runs `stapelCheckFast -x stapelCheckWeb` and `stapelCheckWeb` as two parallel jobs (`fast`, `fast-web`); their union is `stapelCheckFast` | any OS (CI: Linux) |
| `./gradlew stapelCheck` | `stapelCheckFast` + `iosSimulatorArm64Test` + Dokka gate + staging publish | macOS |
| `scripts/docs-changed.sh` | Dokka gate of the modules changed against `origin/main`; not in the hook, it takes minutes. Not seen: an unchanged module whose KDoc links to a declaration that moved | any OS |
| `./gradlew -p build-logic check` | TestKit inversion tests of the gates | any OS |
| `./gradlew publishAllPublicationsToStagingRepository && scripts/verify-artifacts.sh && ./gradlew -p consumer-smoke check` | staging repo, artifact layout, a separate build consuming by coordinates | any OS, all targets (CI: Linux); the consumer's iOS tests run only on macOS |
| `./gradlew :<module>:stapelCheckFast` | the same for one module | |

Task-name selection runs a task in every project that has it, so
`./gradlew iosSimulatorArm64Test` or `./gradlew dokkaGeneratePublicationHtml`
covers all modules.

## Gates

| Gate (task) | Rule | Fails when | Data it reads |
|---|---|---|---|
| explicit API (compiler) | D12 | a public declaration lacks an explicit visibility / return type | — |
| warnings as errors (compiler) | | any Kotlin warning in main or test code | — |
| `checkPackageRoot` | R2 | a `.kt` file's package is not the module's derived package (or below) | module directory |
| `checkSourceSets` (UI families) | D2 | a UI library has `src/{android,ios,jvm}Main` without `stapel { platformSubject("…") }` | — |
| `checkModuleDocs` (published) | §13 | `README.md` or `MODULE.md` missing | — |
| `checkPublishedDescription` (published) | Central | `stapel { description }` missing | — |
| `checkKoinLeak` | R6 | `org.koin` appears in main sources outside `<pkg>.di` | — |
| `checkWasmReady` (pure families) | D2 | a `commonMain` external dependency is not in `gradle/wasm-ready.txt` | `gradle/wasm-ready.txt` |
| `checkWasmTargets` (root) | web | a Kotlin multiplatform module has no `wasmJs` target and no line in the opt-out file; a line has no reason, names no module, or names a module that has the target; a module with the target depends on one without it | `gradle/wasm-opt-out.properties` |
| `wasmJsBrowserTest` (every module with the target) | web | a test fails in headless Chrome (Karma + Mocha, 60 s per test; `gradle/karma.config.d`, which starts a Compose module's tests only after Skiko's wasm has loaded and also serves a second local origin with credentialed CORS and a local WebSocket server for the cookie-transport and socket tests), or `CHROME_BIN` is unset / not executable (the task fails with the fix, never skips) | `CHROME_BIN` |
| `checkTestsReturnTheirRun` (every module with the target) | G-T2 | a function in the browser's test sources starts `runTest` / `runComposeUiTest` / `runSkikoComposeUiTest`, itself or through a helper of its class, file or package, and does not return it: the browser gets no promise to wait for, so the test is green whatever it asserts. Cannot see a helper called on another object, inherited or taken from another module, or work launched inside a run and never joined | the `wasmJs` test compilation's source sets |
| `kotlinWasmStoreYarnLock` (root) | R1 | the npm dependencies resolve to anything other than `kotlin-js-store/wasm/yarn.lock` (`./gradlew kotlinWasmUpgradeYarnLock` after a deliberate change) | `kotlin-js-store/wasm/yarn.lock` |
| `checkWebSize` (`:showcase:web`, in `check`) | web | the production build's `.wasm` or `.js` (raw or gzip -9) exceeds the base plus the caps of the bricks in the showcase; a brick with a demo has no `brick.<key>` line (the message names the line to add), a line names no such brick, or a cap above the default has no reason | `showcase/web/web-size-budget.properties` |
| `webSmoke` (`:showcase:web`, in `check`; skipped when `CHROME_BIN` is unset) | web | in headless Chrome over the production build: the address does not follow a typed page, or back / forward / a reload on a deep address / back out of the app do not behave like a site; the browser check does not load the app on the real browser, or does load it (or shows no localised page) with WebAssembly, WasmGC, the exception encoding or WebGL 2 stubbed away; no story is announced; a console error on the home page or the glass story | `showcase/web/scripts/smoke.mjs`; report and screenshots in `showcase/web/build/reports/web-smoke` |
| `checkSourceRules` | G-R1/G-R2/G-T1 | library main sources outside `stapel-runtime` use `Dispatchers.*`, `Clock.System`, `System.currentTimeMillis`, `Random.Default` (or the `Random` companion as a value), `Uuid.random()`, platform locale or time zone (G-R1); any library main source uses `runCatching`, a `catch (Throwable/Exception)` not preceded by a rethrowing `CancellationException` clause (and not rethrowing itself), or a `CancellationException` clause that does not rethrow (G-R2); a JUnit 5 test (tools, e2e) with an expression body lacks `: Unit` (G-T1). Comments and strings are ignored. | `gradle/source-rules-baseline.txt` (dated exceptions; a stale line fails) |
| `checkSourceRules` G-X2 (vendor-free families: substrate, substrate-ui, brick domain/UI/adapter/testing) | ARCH-PUSH-ANALYTICS G-X2 | a main-source identifier (import, package, type, function — not a comment or string) contains `firebase` or `appmetrica`; any library's `build.gradle.kts` declares `cinterop(s)`, `swiftPMDependencies` or `cocoapods` (ruling K3: vendor SDKs reach iOS through an app-shell Swift bridge) | — |
| `checkStapelLint` (every module with Kotlin sources) | docs/lint.md | a Stapel detekt rule (`stapel-lint-rules`: raw colours, hard-coded copy, untracked interactions, non-English source, mixed-script words, rebuilt permission kinds, iOS post-floor symbols, session fallbacks, raw network/storage/socket outside their seams, session credentials attached outside the origin check, suppressions without a reason, direct skin slots) finds something its module's baseline does not hold, or the baseline holds a finding that no longer occurs | `<module>/lint-baseline.txt` (ratchet; `stapelLintBaseline` rewrites it), `gradle/stapel-lint.yml` (path exemptions) |
| `checkIosUsageKeys` (`stapel-permissions-<kind>`) | docs/lint.md | a permission kind module has no line in `gradle/ios-usage-keys.properties` (the table its POM property `stapel.ios.usageDescriptionKeys` is written from) | `gradle/ios-usage-keys.properties` |
| `checkDependencyDirection` sensor 2, G-X2 | ARCH-PUSH-ANALYTICS G-X2 | a feature module other than `stapel-{analytics,push}-{firebase,appmetrica}` resolves `com.google.firebase:*`, `io.appmetrica*:*` or `com.google.android.gms:play-services-{measurement,ads}*` on any main classpath of any target | — |
| `checkLibraryLines` (KMP modules) | one library line | a JetBrains module and its androidx twin resolve on one classpath: on klib/metadata classpaths always (duplicate `unique_name` breaks intermediate source sets), on jar classpaths unless the JetBrains artifact is a redirect | `REDIRECT_SHIMS` in build-logic, catalog `androidx-*` versions |
| `checkDependencyDirection` sensor 1 | D6 | a declared main project edge breaks the layer table, the same-brick rule, the rules of a brick's parts (main → part, part → another part, part → another brick) or the substrate rank order | `gradle/substrate-ranks.properties` |
| `checkDependencyDirection` sensor 2 | D6/D9/R9/R1 | a resolved main compile/runtime classpath (any target) holds Compose / koin-compose / navigation in a pure module, Room/SQLite outside `*-room`, Material outside the skin, Coil on a brick-UI compile classpath, or a pre-release coordinate not on the allow-list in a published module (a scoped entry `group:name:version via <group:name> in <module>` admits a stable vendor artifact's transitive pre-release only in that module and only when every dependent is that parent or a sibling entry; declared directly, elsewhere or under another parent it fails; a scoped entry never admits a catalog version) | `gradle/material-allowed.txt`, `gradle/prerelease-allowlist.txt` |
| `checkIosFloor` (root) | iOS floor | an Xcode project (any target or configuration), an xcconfig or an Info.plist `MinimumOSVersion` declares an iOS other than `IOS_FLOOR` (15.0); a Gradle build that links an Apple framework or executable does not pin `osVersionMin` of both iOS konan targets to the floor, or pins another value | `**/*.pbxproj`, `**/*.xcconfig`, `**/Info.plist`, `**/*.gradle.kts` outside build-logic |
| `checkIosBinaries` (root, after the iOS binaries exist; CI `publish-smoke`; `ios-gate.sh` `ios-floor`, `sample-ios`) | iOS floor | a Mach-O object that holds instructions or imports a symbol (test executables, the sample's framework and app, objects bundled in a klib) has an `LC_BUILD_VERSION` / `LC_VERSION_MIN_IPHONEOS` minimum above the floor, or a klib manifest carries a newer `-m…-version-min` option. A data-only object above the floor (no instructions, no imports) is a note, not a failure | `build/staging-repo/**/*.klib`, `*/build/bin/ios*/**/*.kexe`, or `-Pstapel.ios.binaries=<paths>` |
| `checkCatalog` (root) | R1 | a catalog version is a range/`+`/pre-release not on the allow-list; a depcheck exception expired | `gradle/libs.versions.toml`, allow-list, `gradle/depcheck-exceptions.toml` |
| `checkKotlinAbi` | D12 | the public ABI differs from the committed dump | `api/` dumps in the module |
| verifyTestsRan (inside every test task) | D12 | a test task of a module with `commonTest` sources executed 0 tests | JUnit XML |
| `dokkaGeneratePublicationHtml` | D12/R11 | a public/protected symbol has no KDoc (except packages in `ratchetedPackages`), or any Dokka warning (e.g. an unresolved KDoc link) | — |
| `checkBomMembers` (`stapel-bom`) | feature/consumer | the BOM constrains a consumer module or an unpublished one | — |
| `checkNavManifest` (brick UI with a descriptor) | scaffold | the committed `nav-manifest.json` differs from what the library's `StapelBrick` exports | the descriptor class |
| `checkNavParity` (brick UI) | D11 / §4.4 | a destination or embed of `nav-manifest.json` is unknown to the registry, or a shared field (label key, icon, path, level, parent, menu visibility, auth, surface, order; slot, opens, scope, props, breakpoints) differs; or a destination carries a field neither shared nor declared mobile-only (`presentation`, `pane`, `flow`, `pageSlots`, `requires`, `aliases`). Aliases are exempt because the web route plan has none: each one is printed and written to the stamp as a link the web has no route for, and they are compared once the registry entry names `aliases`; or the brick's `platforms.kmp` block (artifact, entries, embeds — what the scaffold's KMP emitter mounts) is not exactly what the library exports; or two destinations of the manifest, or one of a part and one of another UI library of its brick, answer the same links; or a vendored file's sha256 differs from `gradle/composition/pin.json` | `gradle/composition/` (stapel-tools wheel, pinned) |
| `checkKmpRegistry` (root) | scaffold | `kmp-registry.json` differs from what the build exports | published modules, nav manifests, `gradle/released-artifacts.txt` |
| `checkPublishedCatalog` (`stapel-catalog`) | R1 | the generated catalog TOML carries a pre-release version or a consumer module | — |
| `checkReleaseCoordinates` (release path) | R1 | a generated POM / Gradle module file carries a pre-release version — the allow-list does not apply | generated publication metadata |
| `checkDemoCoverage` (`:showcase:gallery`) | showcase | a brick UI module (or a part's) has no `demo` catalogue next to it; a member of a brick's screen table (`interface <Brick>Screens` in its jvm ABI dump) is covered by no story of that brick's catalogue; a `StapelSkin` slot (stapel-ui's dump) is covered by no story; two catalogues share an id | `build/showcase/catalog-index.json` (written by `exportCatalogIndex` from the discovered catalogues), the committed ABI dumps |
| `verifyScreenshots` (`:showcase:gallery`, in `stapelCheck` and `ios-gate.sh`, macOS only) | D12 | a story × state × {Material3, Foundation} × {light, dark} render of a catalogue that has a `snapshots/` directory differs from its baseline by any pixel, a baseline is missing, or an orphan baseline has no story; actual / expected / diff PNGs go to `showcase/gallery/build/showcase/screenshot-report` | `<catalogue module>/snapshots/*.png` |
| `stapelGenerateCheck` (brick domain, once CODEGEN lands) | D4 | regenerated output differs from the committed generated tree | `contracts/` |

### Stories, baselines, docs export

One source, three uses: the story catalogues (`stapel-showcase`; one
`val storyCatalog` per `bricks/<brick>/demo` and `showcase/stories/<x>`) feed
the gallery, the screenshot baselines and the docs export.

- `./gradlew :showcase:gallery:recordScreenshots [-Pstapel.showcase.catalogs=ui]`
  (macOS) renders every story × state × skin × mode at the pinned policy
  (phone frame 390 dp unless the state sets its own `width` —
  `StoryState(width = 1024.dp)` for a two-pane tablet state —, density 1, `en`,
  UTC, reduced motion, default preset, the platform's system font) into
  `<module>/snapshots/`; unchanged pixels keep their file, stale files are
  removed. A picture is taken only once the scene has settled
  (`renderSettled`): every coroutine of the composition (effects,
  `LaunchedEffect`, the recomposer) runs on a frame-driven dispatcher on the
  UI thread, between frames — frame 0 at time 0, then frames at a fixed frame
  time (1 s), the queued work (due delays included) run to completion before
  each frame — until a frame leaves no invalidation and no queued work, at most
  20 frames. The height is measured the same way (content height, at most
  4000 px) unless the story fixes `CanvasOptions(height)`. A state declared
  `StoryState(…, rtl = true, locale = "ar")` is recorded right to left in that
  locale (the RTL baselines: top bar, list item, search field, code field,
  banner, chip, stepper, menu, navigation bar; auth sign-in, code entry,
  sessions). A story whose content opens a popup declares
  `CanvasOptions(height = …)`: an overlay cannot be measured.
- `verifyScreenshots` compares pixel for pixel. Baselines are recorded and
  verified on macOS only (Linux differs in ~4.6 % of pixels, text
  rasterisation); the task is skipped on other systems with that reason. The
  canonical baselines are the maintainer's machine's: record and verify them
  there, never re-record them from a hosted runner. A different macOS / Xcode
  renders differently (measured: macOS 27.2 with Xcode 27.3 against the
  `macos-26` runner moved ~400 baselines of three catalogues), so the manual
  `screenshots` job in `ios.yml` can fail on baselines that pass the local gate;
  its `screenshot-report-<sha>` artifact holds the runner's `actual.png`.
- Comparing on any other machine: the byte-exact `verifyScreenshots` is
  authoritative only where the baselines were recorded, so use
  `scripts/screenshots-compare.sh`:
  - `render <base-rev> <head-rev>` is the main diagnostic. It renders both
    revisions on this machine from `git archive` copies and compares the PNGs
    byte for byte (unchanged / changed / added / removed), so only what the
    change itself moved shows up. It costs two full renders.
  - `tolerant <expected-dir> <actual-dir>` is for reference only. A pixel counts
    when its delta exceeds 0.65 × the local contrast, which hides edge
    antialiasing noise and can hide a colour change in thin strokes. It passes
    no gate.
- `./gradlew :showcase:gallery:exportCatalog` writes
  `showcase/gallery/build/showcase/catalog/` — `catalog.json` (catalogues,
  stories, states with image paths, knobs, coverage, anatomy, snippets) and
  a PNG per story / state / mode (Material 3, density 2) for a docs site.

### The web size budget

`checkWebSize` holds the production build of the showcase to a ceiling it computes itself: the `base.*` lines of
`showcase/web/web-size-budget.properties` (the showcase without any domain brick) plus one cap per brick with a demo.
Nobody edits a total, so two branches that each add a brick do not break each other.

- A new brick adds its own line, `brick.<key>=default`: at most 700 000 bytes of wasm, 250 000 gzip.
- A brick that needs more says why on the line: `brick.<key>=<wasm raw>/<wasm gzip> <reason>`.
- What a brick adds is measured, not guessed: `checkWebSize -Pstapel.showcase.bricks=<key>` against
  `-Pstapel.showcase.bricks=none` (the task prints the sizes before it judges them; `none` is also how the base is measured).
- A part of a brick has a line of its own, `brick.<brick>-<part>`; what it adds is
  `-Pstapel.showcase.bricks=<brick>,<brick>-<part>` against `-Pstapel.showcase.bricks=<brick>`.
- `base.*` moves only when the substrate, the shared UI or `showcase/stories/*` grow, with a new measurement of `none`.
  JavaScript has no per-brick caps: `base.js.*` is the ceiling for the whole build.

The gate sees the sum, not each brick: a brick over its cap is hidden while the others leave room.

### Layer table (sensor 1)

Families are **feature** families (substrate, substrate-ui, capability,
capability-ui, brick domain, brick UI, brick adapter, tool, BOM) or
**consumer** families (showcase, demo, e2e — end products, never published as
libraries; samples and `consumer-smoke` are separate builds of the same kind).
A consumer may depend on every feature family of any brick and on other
consumers; a feature module never depends on a consumer (the gate says so by
name); the "a brick never depends on another brick" rule applies to feature
families only. `checkBomMembers` (on `stapel-bom`) fails when the BOM
constrains a consumer or an unpublished module.

| From \ may depend on | substrate | substrate-ui | capability | capability-ui | brick domain | brick ui | brick adapter |
|---|---|---|---|---|---|---|---|
| substrate | lower rank | | | | | | |
| substrate-ui | ✓ | lower rank | | | | | |
| capability | ✓ | | | | | | |
| capability-ui | ✓ | ✓ | its own | | | | |
| brick domain | ✓ | | | | | | |
| brick ui | ✓ | ✓ | | | same brick | | |
| brick adapter | ✓ | | | | same brick | | |
| part of a brick, domain | ✓ | | | | main domain | | |
| part of a brick, ui | ✓ | ✓ | | | main domain, its own | main ui | |
| demo / e2e / showcase (consumers) | ✓ | ✓ | ✓ | ✓ | any brick | any brick | any brick |
| tool | tools only | | | | | | |

A brick's main modules never depend on a part, nor does a part on another part or another brick
(docs/adding-a-module.md, "A part of a brick").

Test configurations are not edges. There is no per-module escape hatch; the
only exception file is `gradle/depcheck-exceptions.toml` (empty, each entry
with an expiry date).

### One library line (lifecycle, savedstate, navigationevent)

Compose Multiplatform 1.12.2 asks for both the androidx libraries
(`androidx.lifecycle` 2.11.0, `androidx.savedstate` 1.4.0, …) and older
JetBrains "redirect" artifacts (`org.jetbrains.androidx.lifecycle` 2.9.6,
`org.jetbrains.compose.annotation-internal` 1.10.0, …). The redirects carry no
code, but their metadata klibs share names with the androidx ones, which fails
any `iosMain`/`skikoMain` compilation under `-Werror`. Every configuration
substitutes them by their androidx targets (`REDIRECT_SHIMS`, versions from
the catalog, taken from the published `.module` files), and
`checkLibraryLines` fails when a twin pair shows up anyway. When Compose
Multiplatform moves, re-read the `.module` files and move the catalog's
`androidx-*` versions with it.

### Tests that did not run

- `verifyTestsRan` (in every test task, `wasmJsBrowserTest` included) fails a
  module whose `commonTest` has tests but whose target executed none.
- JUnit 4 (Kotlin multiplatform tests on jvm/Android) fails a non-void test
  method loudly; JUnit 5 (tools, e2e) skips it silently, which G-T1 prevents
  statically. Counting declared `@Test` functions against executed ones per
  target is not done: source sets map to targets differently (`skikoTest`
  never runs on Android), so the count would need a per-target source map; the
  static rule covers the one silent mode we know.

### What the gates cannot see

- Reflection / service-loader / string-keyed coupling between modules (covered by
  the end-to-end run of a brick, not here).
- Whether a KDoc is *true* — Dokka only proves it exists.
- Ambient state reached indirectly (a third-party library reading the clock),
  or through an alias the source scan does not know (`import … as X`).
- Whether `wasm-ready.txt` is honest beyond what compiles: every module with
  the target is compiled and tested for `wasmJs`, so a line that is wrong for
  a used API fails there, but a line is still a claim about the whole library.
- The browser beyond one headless Chromium: Firefox, Safari, mobile browsers
  and a real GPU are not run (WebGL runs on SwiftShader). The browser check
  probes features, so an untested browser that has them is admitted.
- How long a browser test took: the times in `wasmJsBrowserTest`'s XML are no
  evidence either way. Karma's Kotlin reporter writes a suite's results in one
  burst and the Kotlin plugin stamps them on arrival, so a test that waited 4 s
  reads `0.0`; whether a test is waited for is `checkTestsReturnTheirRun`'s question.
- Android device behaviour: there is no emulator image; device tests are not
  enabled and report "not run".
- The exposure lint (private names) runs in the pre-push hook on the pushing
  machine, not in CI (CI has an empty list).

## Reading a failure

Every gate message names the module, the rule and the fix. Examples:

```
checkDependencyDirection failed:
  - stapel-auth (BRICK_DOMAIN) -> stapel-chat (BRICK_DOMAIN) via commonMainApi: forbidden by the layer table
    (BRICK_DOMAIN may depend on SUBSTRATE). Fix: declare the interface in the substrate and wire the two in the app.
  - stapel-auth: org.jetbrains.compose.runtime:runtime:1.12.2 on jvmCompileClasspath (via project :stapel-network)
    — D6: domain and pure substrate libraries have no Compose.
```

## The reference app (`samples/shop-mobile`)

A separate Gradle build consuming everything by coordinates (staging repo or
mavenLocal), built the way the scaffold's KMP emitter builds an app. It is
checked in three places. CI job `sample` (Linux, after `publish-smoke`):
`stapelGenerateCheck`, `checkStapelTokens`, the tests and walks on JVM, desktop
jar, Android `assembleDebug`, the consent gate of the Firebase build. CI job
`sample-web` (Linux): `:shared:wasmJsBrowserTest` and `:webApp:webSmoke` in
headless Chrome. `ios-gate.sh` step `sample-ios`: the tests and walks on the iOS
simulator, the iOS framework, then `scripts/ios-smoke.sh` (xcodebuild,
simulator launch, log markers `stapel.app.ready` / `stapel.nav <id>`, a link
handed to the app → `stapel.link <destination id> opened`, screenshots). The smoke reads the
markers from the app's own marker file in its data container (launch argument
`-stapelLogFile`) as well as from the unified log, whose filtering differs between
simulator runtimes; an app that exits or crashes while a marker is awaited fails
at once, with `diagnose.log` (marker file, crash report, `log show`) and
`failure.png`. The stands come up first (`bricks/auth/e2e/stand/stand.sh up`,
127.0.0.1:18731, and the profiles one, 127.0.0.1:18761; Python 3.12), so the sign-in walk (`SignInWalkTest`, compiled in with
`-Pstapel.walk.baseUrl=<url>`) runs on JVM and on the simulator, and
`ios-smoke.sh --uitest` runs the XCUITest suite against it; the stands go down
afterwards. Artifacts (`samples/shop-mobile/build/ios-smoke`): screenshots, `markers.log`,
`diagnose.log`, `uitest.log`, `uitest.xcresult`.

**A simulator that does not answer about notifications.** iOS may leave
`getNotificationSettings` without an answer: the iOS 27.0 simulator was seen silent
for 11 and 21 minutes after a boot, for an app without this SDK too, while iOS 17.0
answered in milliseconds on the same machine. A restart begins the silence anew, so
nothing restarts the simulator. `ios-smoke.sh` keeps two things apart: the
start-up marker `shop.permissions notifications=…` must come within 30 s whatever iOS
does (`Unknown` past the SDK's limit), and one launch of the run must carry a real
answer. Without one the app is launched again every 2 minutes, for at most 15 minutes
(`IOS_SMOKE_ANSWER_SECONDS`), then the smoke is red with "iOS did not answer the
notification settings query in N launches". The UI suites run after the answer: the
sheet after sign-in needs it. The simulator is booted before the build, so part of the
silence passes meanwhile; one left booted long enough answers at once. The silence
itself is tested without a simulator's help: `IosSilentCentreTest`.

## The iOS floor

The minimum iOS of everything iOS-facing is **15.0**: `IOS_FLOOR` in
`build-logic/convention/src/main/kotlin/stapel/conventions/IosFloor.kt` (owner
ruling 2026-11-20). Where it is applied:

- every iOS target of every library: each binary (test executables) is linked
  with `-Xoverride-konan-properties=osVersionMin.ios_arm64=15.0;osVersionMin.ios_simulator_arm64=15.0`.
  Kotlin 2.4 has no Gradle DSL for the minimum OS (the `swiftPMDependencies`
  deployment targets cover SwiftPM import only); the konan property override is
  the route. Kotlin 2.4.21's own default is 15.0 too — the pin keeps a compiler
  update from moving the floor silently. Published klibs are IR and carry no
  minimum; `checkIosBinaries` still reads their manifests and bundled objects;
- `samples/shop-mobile`: `IPHONEOS_DEPLOYMENT_TARGET = 15.0` at project level
  (app and XCUITest targets) and the same override in `shared/build.gradle.kts`;
  `ios-smoke.sh` fails when the built app's minimum is not the project's;
- the scaffold's KMP emitter (stapel-tools `composition/kmp/templates`), kept
  equal to the sample by stapel-tools' parity test.

**Availability rule.** API newer than the floor is called only behind an
availability check with a working iOS 15 path: Swift `if #available(iOS N, *)` /
`@available`, Kotlin/Native an OS version check
(`NSProcessInfo.processInfo.isOperatingSystemAtLeastVersion`) or
`respondsToSelector` with a fallback. Swift enforces it at compile time against
the deployment target (an unguarded newer API is an error, and a guarded newer
class is weak-linked). Kotlin/Native does not: the platform klibs carry no
`introduced` versions, so an unguarded call compiles and fails at run time on
an older iOS.

The guard covers **methods only**. Kotlin/Native imports every Objective-C
*class* it references as a strong (non-weak) undefined symbol, so a class
introduced after the floor breaks the launch on an older iOS even when every
use sits behind a version check: the dynamic linker cannot bind
`_OBJC_CLASS_$_<Class>` and stops before any Kotlin code runs. Only methods
(and properties) of classes that exist at the floor can be guarded; a newer
class must not be referenced from Kotlin at all — reach it through the app
shell's Swift (which weak-links it under `#available`) or by name at run time
(`NSClassFromString`, then messages through a floor-era type). Verified
2026-12-02 with a minimal program (Kotlin/Native 2.4.21, `konanc -target
ios_simulator_arm64`, `osVersionMin` 15.0, `AVAudioApplication` — iOS 17 —
used only inside `isOperatingSystemAtLeastVersion(17.0)`): the binary's
`LC_BUILD_VERSION` says `minos 15.0`, and `nm -m` lists
`(undefined) external _OBJC_CLASS_$_AVAudioApplication (from AVFAudio)` —
external, not `weak external`; every class import of the test binaries reads
the same way (e.g. `stapel-permissions-platform`'s `AVAudioSession`,
`CBManager`). That a strong missing symbol aborts the launch is the dynamic
linker's documented behaviour, not executed here (no iOS 15/16 runtime, see
below).

**What `checkIosBinaries` could add (described, not implemented).** The same
`nm -m` over the binaries it already reads lists every non-weak undefined
`_OBJC_CLASS_$_<Class>`; the check would fail any class whose introduction is
above `IOS_FLOOR`. What it lacks is that table: Xcode 27 ships only the current
iOS SDK, whose `.tbd` stubs list symbols without versions, and the iOS 15 SDK
is not installable with the toolchains in use. The table would come from the
current SDK's headers (`API_AVAILABLE(ios(N))` / `NS_CLASS_AVAILABLE_IOS(N)` on
each `@interface`), generated into a committed file per Xcode update, with an
inversion fixture (an object file importing a post-floor class must fail, a
floor-era class must pass). Until then the rule is reviewed by hand: grep
`iosMain` for platform classes and check each class's availability. Reviewed by hand (audit
2026-11-20: every platform call in `iosMain` and the sample's Swift shell is
iOS ≤ 12 API; none needs a guard) and executed by `sample-oldest-ios` where an
iOS 17 runtime is installed.

**What is proven where.** Compose Multiplatform 1.12.2 itself supports iOS 14
and later. `checkIosFloor` + `checkIosBinaries` prove the build targets 15.0 by
inspecting what was declared and linked. The oldest iOS that can be **executed** is
17, and it is executed only where an iOS 17 runtime is installed; elsewhere the
step is skipped, and the receipt and the trailer (`skipped=<n>`) say so: Xcode 27
supports simulators and devices from iOS 17
([developer.apple.com/support/xcode](https://developer.apple.com/support/xcode/)).
`sample-oldest-ios` in `ios-gate.sh` runs the sample's launch smoke, deep link,
the sign-in walk and the XCUITest suite on an installed iOS 17.x runtime, and is
an explicit `SKIP` without one:

```sh
DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer xcodebuild -downloadPlatform iOS -buildVersion 17.5 -architectureVariant universal
```

The command's form is from `xcodebuild -help`; the download has not been run
here. Without `-architectureVariant universal`, Xcode 27.2 offered 26.0 and
later only. A disk image from developer.apple.com can be added instead with
`xcrun simctl runtime add <dmg>`. The manual `ios.yml` job runs on iOS 18.5, the
oldest hosted runtime (`macos-15`, Xcode 26.3; the `macos-14` image with iOS 17
is refused by GitHub), so it does not execute the floor. iOS 15 and 16 are
covered by binary inspection only: running them takes a real device, with a
distribution-signed build or an Xcode 26 to install it.

Known note: Skiko's ICU data object (`libicu.icudtl_dat.o`, a 6 MB table, no
instructions, no imports) is tagged minimum iOS 18.5; the app link prints
`ld: warning: object file … was built for newer 'iOS-simulator' version (18.5)
than being linked (15.0)`. It cannot call an API, so `checkIosBinaries`
reports it as a note. Upstream: SKIKO-1210 ("Pass the minimum iOS target to ASM flags when building
Skia") names this exact warning as a false positive (the minimum reached the C flags, not the ASM
flags, so the data object took the build Xcode's version); fixed for Skiko 0.157.0, not yet on Maven
Central (latest 0.156.1, measured 2026-11-20). Only the simulator object is affected: the
`ios_arm64` (device) ICU object is tagged 14.0. Neither Compose Multiplatform 1.12.2 (Skiko 0.150.2,
the newest 1.12 patch) nor 1.13.0-rc01 (Skiko 0.156.1) carries the fix. Compose Multiplatform's own
documented iOS minimum is 14; raising it to 15 is CMP-10511 (target 1.14.0-alpha01).

## CI jobs and the `ci-ok` verdict

Every automatic job runs on Linux: `build-logic`, `fast`, `fast-web`, `docs`,
`publish-smoke`, `sample`, `sample-web`, each for every commit, and `apple-gate`
for pushes to `main`. No job waits for
a macOS runner; the jobs that need Xcode are in `ios.yml`, started by hand.
`ci-ok` needs exactly the other jobs of `ci.yml` but `apple-gate` and runs
`scripts/ci-verdict.sh` over them: `GREEN`; `SUPERSEDED by <sha>` (no job
failed, a job was cancelled before it got a runner and the branch moved on; red,
the commit is unverified); or `FAILED`. Rules and inversions: `CiWorkflowTest`.

## ABI dumps

`./gradlew :<module>:updateKotlinAbi` writes the reference dump; commit it with
the change that moved the public surface. `checkKotlinAbi` is part of `check`
and `stapelCheckFast`. Types and members annotated with `@InternalStapelApi`
are excluded.

Compiler-generated Compose singletons (`ComposableSingletons$<File>Kt`, whose
`getLambda$<hash>$<module>` members change hash whenever a callee's signature
in another module changes) are excluded from every dump by the class-name
filter `**.ComposableSingletons**` (KGP `abiValidation.filters.exclude.byNames`,
shared by the JVM and klib dumps; klib dumps never listed them). `$stable`
fields and `$stableprop` members stay: their names do not move with callees.
TestKit fixture: a callee's signature change leaves a dependent's dump
unchanged.
