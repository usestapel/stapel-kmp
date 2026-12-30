# Adding a module

This is the entry point for anyone (human or agent) creating a module in
stapel-kmp. You create a directory with a `build.gradle.kts`; settings discovers
it. You never edit `settings.gradle.kts`, `gradle/libs.versions.toml` or
`build-logic/` — those are owned by the build. If you need a library that is not
in the catalog, or a gate data change (a substrate rank, a wasm-ready line), ask
the build owner for a one-line change.

## 1. Pick the family

| You are writing | Directory | Gradle project = Maven artifact | Kotlin package | First line of `build.gradle.kts` |
|---|---|---|---|---|
| Pure substrate (no Compose) | `substrate/stapel-<x>/` | `stapel-<x>` | `stapel.<x>` (dashes → dots) | `id("stapel.substrate")` |
| Compose substrate | `substrate/stapel-<x>/` | `stapel-<x>` | `stapel.<x>` | `id("stapel.substrate-ui")` |
| Optional backend capability | `capabilities/stapel-<x>/` | `stapel-<x>` | `stapel.<x>` | `id("stapel.capability")` |
| Compose half of a capability | `capabilities/stapel-<x>-ui/` | `stapel-<x>-ui` | `stapel.<x>.ui` | `id("stapel.capability-ui")` |
| Brick domain library | `bricks/<brick>/domain/` | `stapel-<brick>` | `stapel.<brick>` | `id("stapel.brick-domain")` |
| Brick UI library | `bricks/<brick>/ui/` | `stapel-<brick>-ui` | `stapel.<brick>.ui` | `id("stapel.brick-ui")` |
| Platform adapter of a brick | `bricks/<brick>/adapters/<x>/` | `stapel-<brick>-<x>` | `stapel.<brick>.<x>` | `id("stapel.brick-adapter")` |
| Part of a brick, domain | `bricks/<brick>/parts/<part>/domain/` | `stapel-<brick>-<part>` | `stapel.<brick>.<part>` | `id("stapel.brick-domain")` |
| Part of a brick, UI | `bricks/<brick>/parts/<part>/ui/` | `stapel-<brick>-<part>-ui` | `stapel.<brick>.<part>.ui` | `id("stapel.brick-ui")` |
| Demos of a part's UI (unpublished) | `bricks/<brick>/parts/<part>/demo/` | `stapel-<brick>-<part>-ui-demo` | `stapel.<brick>.<part>.ui.demo` | `id("stapel.brick-demo")` |
| Demos of a brick's UI (unpublished) | `bricks/<brick>/demo/` | `stapel-<brick>-ui-demo` | `stapel.<brick>.ui.demo` | `id("stapel.brick-demo")` |
| End-to-end tests (unpublished) | `bricks/<brick>/e2e/` | `stapel-<brick>-e2e` | `stapel.<brick>.e2e` | `id("stapel.brick-e2e")` |
| Test kit of a brick for apps | `bricks/<brick>/testing/` | `stapel-<brick>-testing` | `stapel.<brick>.testing` | `id("stapel.brick-testing")` |
| Published Gradle plugin for apps | `tools/<a>/gradle-plugin/` | `stapel-<a>-gradle-plugin`, id `<group>.<a>` (`-gen` dropped) | `stapel.tools…` | `id("stapel.gradle-plugin")` |
| The published version catalog | `catalog/` | `stapel-catalog` | — | `id("stapel.catalog")` |
| JVM tool / generator (unpublished in v0) | `tools/<a>/<b>/` | `:tools:<a>:<b>` | `stapel.tools…` | `id("stapel.jvm-tool")` |
| Showcase library (unpublished) | `showcase/<a>/` | `:showcase:<a>` | `stapel.showcase…` | `id("stapel.showcase")` |
| Stories of a substrate module (unpublished) | `showcase/stories/<x>/` | `:showcase:stories:<x>` | `stapel.showcase.stories.<x>` | `id("stapel.showcase")`, exports `val storyCatalog` |
| Room storage (only `*-room` artifacts) | `substrate/stapel-<x>-room/` | `stapel-<x>-room` | `stapel.<x>.room` | `id("stapel.substrate")` + `id("stapel.room")` |

Add-on plugin for any Kotlin module: `id("stapel.serialization")`
(serialization compiler plugin + `kotlinx-serialization-json` as `api`;
`stapel.brick-domain` already includes it).

The Maven group (`stapel.group` in `gradle.properties`, provisionally
`io.github.usestapel`) is **not** part of the package: packages are rooted at
`stapel` (ruling R2). `checkPackageRoot` fails any file outside the derived
package.

## 2. Minimal module

```kotlin
// substrate/stapel-result/build.gradle.kts
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Result and error types for Stapel clients." // POM description, required when published
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelRuntime)            // other modules: typesafe accessors
            implementation(libs.kotlinx.coroutines.core) // libraries: catalog aliases only
        }
        commonTest.dependencies {
            implementation(libs.turbine)
        }
    }
}
```

Files every published module needs: `README.md` (human entry: what, coordinates,
ten-line usage) and `MODULE.md` (seams, invariants, what not to do) —
`checkModuleDocs`. Sources go to `src/commonMain/kotlin/stapel/<x>/…`, tests to
`src/commonTest/kotlin/…`.

What the family plugin gives you, so you do not write it:

- targets `android` (Android-KMP library, compileSdk 37, minSdk 24, host tests on),
  `jvm`, `iosArm64`, `iosSimulatorArm64`; JVM bytecode 17;
- explicit API mode, all warnings as errors, progressive mode;
- `kotlin("test")` + `kotlinx-coroutines-test` in `commonTest`;
- ABI validation, Dokka gate, publishing coordinates/POM, all `check*` gates.

## 3. Rules a module build file must respect

- **No repositories, no versions.** Repositories live in settings
  (`FAIL_ON_PROJECT_REPOS`); versions live in the catalog.
- **Dependency direction** (`checkDependencyDirection`, docs/gates.md): domain →
  substrate only; UI → its own domain + substrate; a brick never depends on
  another brick; a brick's part depends on its main modules, never the other way
  round (section 6); substrate edges go downward by rank
  (`gradle/substrate-ranks.properties` — a new substrate module needs a rank
  there, ask the build owner).
- **Koin** only in the package `<module package>.di`, holding the one public
  `<module>Module()` factory (R6, `checkKoinLeak`). The factory is a
  **function, never a `val`**: a Koin `Module` value keeps its `single`
  instances, so two applications (or two tests) loading one value share them.
  Constructors stay plain; the factory only calls them with `get()`. Prove the
  factory with a graph test that composes it through `stapelKoin` with the
  modules it needs and resolves every binding (see
  `substrate/stapel-cache-session/src/commonTest/.../GraphTest.kt`).
- **No ambient platform state** in library main sources (`checkSourceRules`,
  G-R1): take `StapelDispatchers`, `kotlin.time.Clock`, `IdGenerator`, a
  seeded `Random`, `LocaleProvider` and `TimeZoneProvider` from
  `stapel-runtime` — never `Dispatchers.*`, `Clock.System`, `Random.Default`,
  `Locale.getDefault()`, `NSLocale.currentLocale`. Not even as a default
  parameter value: derive one from an injected seam instead (e.g.
  `Random(clock.now().toEpochMilliseconds())`).
- **Never swallow cancellation** (G-R2): no `runCatching`; put
  `catch (e: CancellationException) { throw e }` before any
  `catch (e: Exception)` / `Throwable`.
- **Pure libraries' `commonMain`** may only use dependencies listed in
  `gradle/wasm-ready.txt` (`checkWasmReady`).
- **UI libraries are `commonMain`-only** unless
  `stapel { platformSubject("why") }` (`checkSourceSets`). With a subject,
  put iOS code in `src/iosMain` (one set for both iOS targets): intermediate
  source sets compile since the build substitutes the JetBrains lifecycle /
  savedstate / navigationevent redirects by their androidx targets
  (`checkLibraryLines`). If your code calls an API that only arrives through
  such a redirect (for example `NavigationBackHandler` from
  `androidx.navigationevent:navigationevent-compose`), declare the androidx
  coordinate from the catalog: the common metadata compilation does not see a
  module reached only through a substitution.
- **Compose UI tests** (`runComposeUiTest` from
  `androidx.compose.ui.test.v2`) go to `src/skikoTest`: they run on jvm
  desktop (headless locally, under xvfb on Linux CI) and on the iOS simulator;
  Android host tests do not run Compose UI. A skin is held to
  `showcase/skin-contract` (`assertSkinContract`,
  `assertTopBarSurvivesLargeText`); call them from the skin's own tests.
- **Material** only in `stapel-ui-material3` (R9); brick UI never sees Coil.
- **Room** only in `*-room` artifacts with `id("stapel.room")`; schemas are
  committed under `schemas/`. Proven on every target (Room 3.0.3 + KSP 2.3.14 +
  bundled SQLite 2.7.1) by a build probe, now replaced by
  `substrate/stapel-cache-room` as the reference module. What it showed:
  - keep Room types (`@Database`, `@Dao`, `@Entity`) `internal`; a public
    `RoomDatabase` subclass drags Room's KDoc (unresolvable links) into the
    Dokka gate;
  - the builder is platform API: an `internal expect fun …Builder()` with
    actuals in `androidMain`/`jvmMain`/`iosMain` calling
    `Room.inMemoryDatabaseBuilder<T>()` / `Room.databaseBuilder<T>(path)`;
  - the `@ConstructedBy` `expect object` needs `-Xexpect-actual-classes`, which
    `stapel.room` sets for `*-room` modules only;
  - Android host tests cannot load the bundled SQLite JNI library, so database
    tests go to `src/sqliteTest` (runs on jvm + iOS simulator); `commonTest`
    still runs on all three.
- **Room** rules in short: Room types `internal`; one database per partition
  owned by the storage library; `RoomCacheOptions.ioContext` is the app's
  `StapelDispatchers.io` (no default); bump `STORE_FORMAT` whenever the stored
  payload or key encoding changes (old files are recreated empty, the cache
  is disposable).
- **Generated code** (brick domain): `src/commonMain/generated/kotlin` is already
  a source root. Generated packages that are under the KDoc ratchet (R11) are
  declared with `stapel { ratchetedPackages.add("stapel\\.auth\\.api(\\..*)?") }`;
  everything else must have zero undocumented public symbols.
- **Internal-but-public** cross-module API carries `@InternalStapelApi`
  (from `stapel-result`); it is excluded from ABI dumps and docs.

## 4. Generators (CODEGEN / tokens)

`stapel.brick-domain` registers `stapelGenerate` and `stapelGenerateCheck` as
soon as the project `:tools:codegen:cli` exists. They run
`stapel.tools.codegen.cli.MainKt` (constant `CODEGEN_MAIN_CLASS`) with:

```
gen [--check] --module stapel-<brick> --brick <brick> --repo-root <abs path>
```

`--check` must regenerate into a temp dir and exit non-zero on any difference.
`stapelGenerateCheck` is part of `check` and `stapelCheckFast`. Any other module
(e.g. `stapel-tokens`) may register its own tasks with these two names in its
own build file; the root lifecycle picks them up by name.

## 5. A brick end to end

1. **Pin the contract.** Copy the brick's committed contract files from the
   backend repository at a released tag into `contracts/<brick>/`
   (`schema.json`, `errors.json`, `flows.json`, `capabilities.json`) and write
   `pin.json` with the repository, tag and the commit sha taken from
   `git rev-parse '<tag>^{commit}'` output — never typed by hand. A contract
   gap is fixed in the backend schema and re-pinned; the generator does not
   paper over it.
2. **Cache plan.** Write `contracts/<brick>/cache.json`: per query operation
   its read policy, persistence, scope (user/app), sensitivity and offline
   use; per mutation the key patterns it invalidates and whether it may be
   queued offline. The generator turns it into `<Brick>Keys`, hints and
   `<Brick>Invalidation`.
3. **Generate.** `./gradlew :stapel-<brick>:stapelGenerate` writes
   `bricks/<brick>/domain/src/commonMain/generated/kotlin`; commit the tree.
   `stapelGenerateCheck` (part of `stapelCheckFast`) fails on any drift.
   Undocumented schema elements are counted against the ratchet in
   `contracts/<brick>/ratchet.json`; the count only goes down.
4. **Domain** (`bricks/<brick>/domain`, hand-written next to the generated
   tree): repositories over `stapel-cache` (`observe` with the generated keys
   and hints, invalidation after mutations), presenters in `.presentation`
   (state + effects, no navigator), the Koin factory `<brick>Module()`.
   Tests use `stapel-testing` (`FakeApiTransport` by operation id,
   `FakeTransport` under the real pipeline) and `stapel-cache-testing`.
5. **UI** (`bricks/<brick>/ui`): stateless screens taking presenter state and
   emitting intents, drawn only through `stapel-ui` wrappers (`StapelButton`,
   `StapelTabs`, `StapelTopBar`, …) so any skin applies; strings in an
   `I18nBundle` per locale; Compose UI tests in `src/skikoTest` under both
   skins, at 200 % text in every shipped locale.
6. **Descriptor and manifest.** In the UI library, one `StapelBrick`
   implementation `stapel.<brick>.ui.di.<Brick>Brick` (no-argument
   constructor; `modules()` must not bind the cache-session binding;
   `navigation(context)` reads the graph only inside composables). Then
   `./gradlew :stapel-<brick>-ui:exportNavManifest` and commit
   `nav-manifest.json`; `checkNavManifest` (drift) and `checkNavParity`
   (shared fields equal the pinned stapel-tools registry) are part of
   `stapelCheckFast`; `./gradlew exportKmpRegistry` and commit
   `kmp-registry.json`. The build generates `internal object
   <pkg>.generated.StapelBuildInfo` (group, artifact id, train version) for
   brick UI libraries. A test kit for apps goes to `bricks/<brick>/testing`.
7. **Demo** (`bricks/<brick>/demo`, `id("stapel.brick-demo")`, package
   `stapel.<brick>.ui.demo`): the brick's stories. The plugin already gives the
   module the brick's UI and `stapel-showcase`. Declare exactly one catalogue at
   the top of the package:

   ```kotlin
   val storyCatalog: StoryCatalog = StoryCatalog(
       id = "<brick>", title = "<Brick>",
       stories = listOf(
           Story("inbox.empty", "Inbox, empty", "Inbox", StoryKind.Screen,
               covers = setOf(StoryTarget.Screen("Inbox"))) { InboxScreen(InboxState(), { event(it.toString()) }) },
       ),
       environment = StoryEnvironment(bundles = listOf(<Brick>UiBundle), locales = listOf("en", "ru")),
   )
   ```

   That is all the registration there is: the gallery's build
   (`stapel.showcase-gallery` on `showcase/gallery`) finds every
   `bricks/*/demo` and `showcase/stories/*` directory and generates its
   registry, so the new stories appear in `./gradlew :showcase:desktop:run`
   with no edit to the showcase. Then:
   - one story per screen state (ids stable, lower case: they name routes,
     snapshots and docs images); `covers` names the members of the brick's
     screen table (`interface <Brick>Screens`) the story draws —
     `./gradlew :showcase:gallery:checkDemoCoverage` (part of
     `stapelCheckFast`) fails while a brick UI has no demo catalogue or a
     screen-table member has no story;
   - a test that renders every story passes an explicit `testTimeout` (`RENDER_TIMEOUT` in the existing
     `*StoriesTest`): the 60 s default measures the machine's load;
   - knobs (`Knob.Flag`, `Knob.enumOf`, `Knob.Text`, `Knob.Number`,
     `Knob.Color`) for what a reviewer should be able to vary, and named
     `StoryState`s for the fixed combinations worth a snapshot;
   - baselines (optional per catalogue, macOS only): `./gradlew
     :showcase:gallery:recordScreenshots -Pstapel.showcase.catalogs=<brick>`
     writes `bricks/<brick>/demo/snapshots/*.png`; once that directory exists,
     `verifyScreenshots` (in `stapelCheck` and `scripts/ios-gate.sh`) holds every
     story × state × {Material3, Foundation} × {light, dark} to it;
   - the web showcase grows by the brick: add `brick.<brick>=default` to
     `showcase/web/web-size-budget.properties` (`checkWebSize` fails without the
     line and names it; docs/gates.md, "The web size budget");
   - the docs export picks the catalogue up too (`exportCatalog`).
   A demo module may keep a desktop entry point for a live app against a
   backend (`bricks/auth/demo` does); its stories still live in the gallery.
8. **End to end** (`bricks/<brick>/e2e`): JUnit 5 tests against a real
   backend started locally (`-Pstapel.e2e.baseUrl=…`); skipped without it.
   Declare expression-bodied tests `(): Unit` (`fun x(): Unit = runBlocking
   { … }`): JUnit 5 silently skips a test method that returns a value
   (G-T1 catches it).

## 6. A part of a brick

A **part** is an optional side of a brick that many apps do not need, in modules of its own, so that an app
without it does not carry it. Example: a `shop` brick has a catalogue every app shows and a seller side
(create an offer, my offers) only some apps have: `bricks/shop/parts/seller/{domain,ui,demo}`.

Make a part when the side is a whole of its own (its own screens and presenters), apps really ship without it,
and it costs them something measured (`checkWebSize`, below). A switch inside the brick (`StapelBrick.axes`) is
enough when only behaviour differs, a slot when the app draws its own; a side that works without the brick's main
modules is a brick, not a part.

Allowed edges (`checkDependencyDirection`):

| From \ may depend on | main domain | main UI | own part's domain | another part | another brick |
|---|---|---|---|---|---|
| part domain | ✓ (given) | | | | |
| part UI | ✓ (given) | ✓ | ✓ (given) | | |
| main domain, UI, adapter, testing | as without parts | as without parts | | | |

plus the substrate, as for any brick module. "Given" edges come from the family plugin; the main UI is a line you write
when the part draws the brick's screens or components. What two parts share goes into the main modules.

The brick has both main modules, domain and UI; the build refuses a part without them.

```kotlin
// bricks/shop/parts/seller/domain/build.gradle.kts -> stapel-shop-seller
plugins {
    id("stapel.brick-domain") // gives api(stapel-shop), and no stapelGenerate
}

stapel {
    description = "Seller side of the shop brick: offers and their state."
}
```

```kotlin
// bricks/shop/parts/seller/ui/build.gradle.kts -> stapel-shop-seller-ui
plugins {
    id("stapel.brick-ui")
}

stapel {
    description = "Seller side of the shop brick: create and manage offers."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.stapelShopUi) // only if it draws the brick's own components
        }
    }
}
```

- **Generated code stays in the main domain.** The brick has one contract and one generated client; a part's domain has no
  `stapelGenerate` and uses the client through the main domain.
- **Descriptor**: `stapel.shop.seller.ui.di.ShopSellerBrick`, `key = "shop-seller"`. An app installs it next to the main
  one: `bricks(ShopBrick(), ShopSellerBrick())`. Its domain's Koin factory is `shopSellerModule()` in `stapel.shop.seller.di`. It
  binds its own classes only; what the main module binds is there already.
- **Navigation**: the part commits its own `nav-manifest.json`. Its destinations keep the brick's ids from the shared
  registry (`shop.my_offers`, not `shop-seller.…`): an id does not change when a screen moves into a part.
  Each id must already be in the brick's entry of the pinned registry (`gradle/composition/`): a new one goes into
  stapel-tools first, then the pin moves. `checkNavParity` compares them with that entry and fails on an id, an embed or a
  link (a path or an alias that matches the same URLs) that the main UI, another part or the manifest itself already declares.
- **Moving a screen out of the main UI** also changes the main UI's exports, and `checkNavParity` fails on the main UI
  where the registry has a `platforms.kmp` block for the brick. Nobody edits its `entries`: stapel-tools derives them
  from its vendored copies of our `nav-manifest.json` files. Commit the new manifests and `kmp-registry.json`; in
  stapel-tools run `python -m stapel_tools.composition.kmp.vendor --from <this checkout>` (it refuses uncommitted
  changes), then `make registry-export`, and release it; here run `tools/composition/vendor.sh <version>`.
  `checkNavParity` stays red from that commit until the new pin.
- **The scaffold does not mount parts yet**: stapel-tools has no `platforms.kmp.parts`. An app adds the part itself, and
  `checkNavParity` prints `not compared: the registry has no platforms.kmp.parts.seller`.
- **Registry**: `kmp-registry.json` lists it at `bricks.shop.parts.seller` with the fields of a brick's UI. Export
  the manifests and the registry as in section 5, step 6, and the ABI dump as in section 7, for its domain and its UI.
- **Demo and size**: the catalogue id is `shop-seller`, the screen table `ShopSellerScreens`, and the part has its own line
  `brick.shop-seller=default` in `showcase/web/web-size-budget.properties`. What it adds to the web build is
  `checkWebSize -Pstapel.showcase.bricks=shop,shop-seller` against `-Pstapel.showcase.bricks=shop`.
- **Names**: kebab-case, and no segment may be a word the brick's own modules use (`ui`, `demo`, `testing`, `api`, …) and the
  artifact may not end like another kind of artifact (`-room`, `-jvm`, …; `RESERVED_ARTIFACT_SUFFIXES`, for a brick too); a part
  may not derive the name of an adapter or of another brick. The build names both directories when they clash.

## 7. Before you hand over

```sh
source scripts/env.sh
./gradlew :stapel-<x>:updateKotlinAbi        # first time, and whenever the public API changes on purpose
./gradlew :stapel-<x>:stapelCheckFast        # jvm + android host tests + all gates + ABI
./gradlew :stapel-<x>:stapelCheck            # + iOS simulator tests + Dokka gate + staging publish (macOS)
git status                                   # the ABI dump under api/ is committed with the change
```

See docs/gates.md for what each gate checks and how to read its failure.
