# shop-mobile — the reference app

What the stapel-tools KMP emitter generates, written by hand once and kept building: a separate Gradle
build that consumes stapel-kmp only by coordinates (the published `stapel-catalog`, `stapel-bom` and the
`io.github.usestapel.codegen` / `.tokens` plugins), never this repository's `build-logic`.

| Path | What |
|---|---|
| `shared/` | KMP library (android, iosArm64, iosSimulatorArm64, jvm, wasmJs): `createShopApp` = one `stapelApp { bricks(AuthBrick(), ProfilesBrick(), ChatBrick(peopleOf = …, directoryOf = …)) }` with `cdnModule()`, `imageCodecModule()`, `stapelImagesModule()` and the permissions layer (`ShopChat.kt`), the shop's own screens, the generated `orders` client, `AppTokens` from `stapel.theme.json`; the device builds add `audioModule()` and push (`ShopDevice.kt`, `src/deviceMain`) |
| `webApp/` | the web app (Kotlin/Wasm in the page of `templates/web-app`: browser check + loader); hash addresses follow the navigation (`index.html#/login`), back / forward / reload behave like a site. Not on the web yet: voice messages (stapel-audio-platform has no browser target), push (stapel-push-firebase's web provider needs a Firebase web project and VAPID key the sample does not carry), a picture picker (attach buttons hidden), Firebase analytics (Android only anyway). The cache is durable in IndexedDB (`cacheIndexedDbModule`): threads, the inbox and the chat outbox survive a reload. The dev environment's `web` base URL is `http://localhost:18791/`; the combined stand allows the page's origin `http://localhost:18793` with credentials (`SHOP_WEB_ORIGINS` in `stand/stand_settings.py`), including the `X-Request-ID` and `X-Verification-Token` headers the app sends |
| skin | `-Pstapel.skin=glass` (default, `gradle.properties`: stapel-ui-glass, the floating navigation island) or `material` (stapel-ui-material3, the docked bar); generated into `APP_SKIN`, read by `shopTheme` |
| chat | the chat tab (`/app/chat`), names and avatars from the profiles brick, "New message" with a people picker over the following and followers lists (`profilesChatDirectory`), links to a conversation (`shopmobile://app/chat?c=<id>`), to a person (`shopmobile://app/chat?u=<id>`) and of a message push (`/chat/<id>?message=<id>`), the platform picture picker (`ShopImagePicker.*.kt`: Android Photo Picker, iOS PHPicker, a desktop file dialog), voice messages; `StapelPermissionsHost` at the root; push's notification prompt after sign-in (opportunistic, `shop.push.after_sign_in`) and on the home button (essential, `shop.push.button`) |
| permissions | the kinds asked (notifications, microphone, photos.pick) are declared in `androidApp`'s manifest and `iosApp/iosApp/Info.plist`; `scripts/check-permissions-declared.sh` checks the built app; the iOS smoke fails on a `Misconfigured` kind in the `shop.permissions` start-up marker, and without a real answer of iOS about notifications (`Unknown` alone is not one; docs/gates.md) |
| `stand/` | the combined stand (auth + profiles + cdn + chat in one daphne process, 127.0.0.1:18791): every service behind the one base URL the app has |
| `desktopApp/`, `androidApp/`, `webApp/` | platform hosts (a `main`, an `Application` + `Activity`, a page) |
| `iosApp/iosAppUITests/` | XCUITest suite (shared scheme `iosApp`): fresh install without a notice, mock-code sign-in against a stand, a deep link through Safari's "Open in …?" prompt, the edge-swipe back, the Keychain vault across relaunches and its wipe on sign-out |
| push | `stapel-push` + `stapel-push-firebase` + `stapel-notifications-push`: `createShopApp(pushProvider = firebasePushModule(…))`, taps attached to `openUrl`, a "Turn on notifications" button on home (never asked at launch). iOS compiles the Swift bridges in place from `../../ios-bridges` (core + firebase) against `firebase-ios-sdk` 13.2.0 (Swift package, exact version) with `FirebaseMessaging`; `iosApp/iosApp/GoogleService-Info.plist` is a **fixture with fake identifiers**; Android applies no google-services plugin (the provider reports unconfigured) |
| `iosApp/iosAppUITests/PushUITests.swift` | the push walk (`scripts/ios-smoke.sh --push`): sign-in, the person turns push on (system prompt), `simctl push` in the background, the banner tapped in SpringBoard opens the order of `data.url`; a push in the foreground |
| `iosApp/` | Xcode project mirroring the official Kotlin Multiplatform wizard (kmp.jetbrains.com, Kotlin 2.4.21 / CMP 1.12.2 template, objectVersion 77, file-system-synchronized groups, direct integration through `:shared:embedAndSignAppleFrameworkForXcode`; no CocoaPods) |
| `contracts/orders/` | the app's own backend module contract (input of the codegen plugin) |
| `stapel.theme.json`, `stapel.environments.json`, `stapel.composition.json` | the scaffold's inputs/outputs |

```sh
# at the repository root, once per change of the libraries:
./gradlew publishAllPublicationsToStagingRepository
cd samples/shop-mobile
./gradlew :shared:stapelGenerateCheck :shared:checkStapelTokens :shared:jvmTest :shared:iosSimulatorArm64Test
./gradlew :desktopApp:run --args=--smoke :androidApp:assembleDebug
# the web build: tests in headless Chrome, the dev server, the production build's smoke (CHROME_BIN)
./gradlew :shared:wasmJsBrowserTest :webApp:webSmoke
./gradlew :webApp:wasmJsBrowserDevelopmentRun
scripts/ios-smoke.sh                                    # xcodebuild + simulator launch + deep link
SHOP_STAND_URL=http://127.0.0.1:18731/ scripts/ios-smoke.sh --uitest   # + the XCUITest suite (fresh install)
SHOP_STAND_URL=http://127.0.0.1:18731/ scripts/ios-smoke.sh --push     # + the push walk (simctl push, banner tap)
# the sign-in walk against a local auth stand (bricks/auth/e2e/stand/stand.sh up):
./gradlew :shared:jvmTest :shared:iosSimulatorArm64Test -Pstapel.walk.baseUrl=http://127.0.0.1:18731/
# the profiles walk (sign in, settings, rename, auth.security inside settings, language, avatar) against a
# stand with auth + profiles + cdn (bricks/profiles/e2e/stand/stand.sh up):
./gradlew :shared:jvmTest :shared:iosSimulatorArm64Test -Pstapel.walk.profilesBaseUrl=http://127.0.0.1:18761/
# the chat walk (two people side by side: sign-in, names, a direct conversation, live text, a reply, a picture
# through the upload queue and the Full HD downscale, the media viewer, two panes at tablet width; screenshots
# in shared/build/walk-shots) against the combined stand (stand/stand.sh up):
./gradlew :shared:jvmTest :shared:iosSimulatorArm64Test -Pstapel.walk.chatBaseUrl=http://127.0.0.1:18791/
SHOP_STAND_URL=http://127.0.0.1:18791/ scripts/ios-smoke.sh --chat   # the app window: permission sheet, home, chat tab
# the web walk against the combined stand, headless Chrome over the production build served on localhost:18793:
# sign in, home, a conversation from the Messages tab, a text, the outbox held across a real reload (IndexedDB),
# still signed in after the reload (cookie session), sign-out (cookie and account database gone); not in webSmoke
./gradlew :webApp:wasmJsBrowserDistribution :kotlinWasmNpmInstall
CHROME_BIN=… NODE_PATH=build/wasm/node_modules node webApp/scripts/web-walk.mjs webApp/build/dist/wasmJs/productionExecutable /tmp/web-walk
```

`-Pstapel.repo=local` resolves from mavenLocal instead of the staging repository.

### The app on an Android emulator

Three commands give a signed-in chat on an emulator out of the box. The `dev` environment points the
emulator at `10.0.2.2:18791` (the host's loopback), and the stand accepts that host. The sign-in code is
the stand's mock code `0000`.

```sh
samples/shop-mobile/stand/stand.sh up                      # the combined stand on 127.0.0.1:18791 (SHOP_STAND_PORT to move it)
./gradlew publishAllPublicationsToStagingRepository        # at the repository root
(cd samples/shop-mobile && ./gradlew :androidApp:installDebug)
```

The Android host is edge to edge: `enableEdgeToEdge()` in `MainActivity`, a `NoActionBar` theme
(`res/values/themes.xml`, a dark one in `values-night`), and `windowSoftInputMode="adjustResize"`, so the
keyboard resizes the window and the composer rides on the IME inset instead of the window panning. A
generated Android host needs the same three pieces.

## Analytics and Firebase

The app wires the `stapel-analytics` hub with opt-in consent (`ShopAnalytics.kt`): nothing leaves the
device until the consent sheet on the home screen says "Allow"; the log sink writes
`stapel.analytics event <kind> <name>` markers; screens are recorded as `page` events by `stapel-app`;
the signed-in account is identified as `sha256Hex(accountId)`.

Google Analytics for Firebase on Android, locally:

```sh
cp /path/to/your/google-services.json androidApp/google-services.json   # gitignored; package io.github.usestapel.sample.shop
./gradlew :androidApp:assembleDebug -Pshop.firebase=true
```

Without the file the debug app runs and logs `stapel.analytics unavailable firebase unconfigured
google-services.json`; `assembleRelease -Pshop.firebase=true` refuses by name. The provider's manifest
keeps Firebase's own collection off (`firebase_analytics_collection_enabled=false`, no `AD_ID`) until
consent; check a build with `scripts/check-consent-manifest.sh`. `androidApp/fixtures/google-services.json`
is a fake for CI builds, never a real project.

iOS (by hand until the scaffold emits it): add `firebase-ios-sdk` 13.2.0 (exact) with the products
`FirebaseCore` and `FirebaseAnalyticsCore` to `iosApp`, copy `ios-bridges/firebase/StapelFirebase.swift`
and `StapelFirebaseAnalytics.swift` (repository root) into `iosApp/iosApp/`, put
`GoogleService-Info.plist` (gitignored) next to them, set `FIREBASE_ANALYTICS_COLLECTION_ENABLED = NO`
in `Info.plist`, export `stapel-analytics-firebase` from the `Shared` framework and pass
`firebaseAnalyticsModule(StapelFirebaseAnalytics.shared)` from Swift.
