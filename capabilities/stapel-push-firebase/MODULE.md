# stapel-push-firebase — module map

## Provides
- common: `FirebasePushBridge` + `FirebasePushListener` (the Objective-C-exportable bridge,
  `FIREBASE_PUSH_BRIDGE_ABI` = 1), `firebasePushProvider(bridge, platform, dispatchers, logger)`.
- Android: `androidFirebasePushProvider(platform, …)` and `androidFirebasePushProvider(platform, dispatchers,
  permissions: SystemPermissions, …)`, `di.firebasePushModule()` (uses a bound `SystemPermissions`),
  `handleFirebasePushIntent(intent)`; internal `StapelFirebaseMessagingService` (declared in this artifact's
  manifest with `POST_NOTIFICATIONS` and `firebase_messaging_auto_init_enabled=false`). The notification
  permission is `stapel-permissions`' (`withPermissions`): its prompt activity, its refusal memory. This
  artifact's own prompt activity and its "asked" preference were removed — one mechanism, not two; the
  bridge's `requestPermission` never prompts.
- iOS: `di.firebasePushModule(bridge)`. jvm: `desktopFirebasePushProvider(…)`, `di.firebasePushModule()`.
- Browser (wasmJs): `webFirebasePushProvider(config, vapidKey, sdk = Bundled, dispatchers, logger)`,
  `di.firebasePushModule(config, vapidKey, sdk = Bundled)`, `FirebaseWebConfig`, `FirebaseWebSdk`. Only
  `getToken` / `deleteToken` of `@firebase/messaging` are called, behind that seam (the SDK's "deprecated"
  note on `getToken` stays there). Tokens are minted on the page's `stapelPwa` worker registration (no
  `firebase-messaging-sw.js`, no `importScripts`: the generated worker reads FCM's web push payload
  itself), single flight (a finished request, answer or error, is never handed out again); a subscription
  made with another application server key is dropped and re-made for the configured VAPID key. The
  permission is the browser's `Notification.permission` (through the permissions layer when
  `SystemPermissions` is bound). Worker messages `stapel.push` become `Received` (foreground = the page is
  visible). While ready, the provider is the page script's tap router (`__stapelPwa.onPushOpen`): a tap
  becomes `Opened` whose `data.url` is the URL the worker and the page checked (never the raw payload
  link), and the controller opens it through the app's `PushLinkOpener` (its refusal: `PushRouting`'s
  `fallbackUri`, as on native) and tells the open listeners. The router claims every tap it gets (the
  controller queues it until the app attaches an opener), so the page navigates by itself only without a
  ready provider (see `stapel-pwa`); `@stapel/pwa`'s router may decline and leave it to the page.
  `Opened.here` says the page's address matched the URL when the tap reached the router; it is information
  only. The address does not follow the app's screen unless the app uses `WebHistory` (off by default; a
  cold start on a deep link shows the start screen), so the controller opens every tap's link, and opening
  the screen already on top is a no-op in `StapelNavigator.open`. A tap replayed through `stapel.push.ready` (a window the tap
  opened, one that was mid-navigation) carries only `notification_id` and `url` in its data, not the
  push's other `data` keys, nor its title and body: an opener or open listener that reads them sees less
  on a cold start than on a live tap.
- **Where the Firebase web SDK comes from** (`FirebaseWebSdk`):
  - `Bundled` (the default): the `@firebase/app` and `@firebase/messaging` npm packages at the exact
    versions in `gradle/libs.versions.toml` (`firebase-web-app` 0.16.8, `firebase-web-messaging` 0.13.4:
    what `firebase` 13.5.1 pins; locked in `kotlin-js-store/wasm/yarn.lock`), dependencies of this
    artifact's browser target; not the umbrella `firebase` package, which would install every Firebase
    product. Third-party code: the Firebase JavaScript SDK is Apache-2.0 (copyright Google LLC); an app
    that ships its web build redistributes it, with its licence. The app's web build bundles it as a chunk of its own, served from the app's origin
    and loaded by a dynamic `import()` at the first token request: a page that never asks for a token
    never loads it, and no other host is involved (no CSP change).
  - `Url(baseUrl)`, opt-in: the SDK imported at run time from another host. Third-party code then runs in
    the page with the session and the DOM; a dynamic `import()` carries no integrity hash, so nothing
    checks what the host serves; the app's CSP must allow that host in `script-src` (a shared CDN host
    serves other scripts too). `baseUrl` must be `https://` and end in an exact version (`…/13.5.1`),
    otherwise the provider reads as unconfigured.
  - `Page`: the app loads the SDK itself and sets `globalThis.__stapelFirebaseMessaging` with
    `getToken(options)` / `deleteToken()` (also the tests' stand-in).
  What the app supplies: the Firebase web config of its web app, the project's public VAPID key (Cloud
  Messaging → Web push certificates), and `stapelPwa { enabled = true }` in the web build.
  Unsupported without Web Push (an iOS Safari tab); unconfigured without config, key or worker.

## Invariants (tests: `FirebasePushProviderTest` on every target, `DesktopFirebasePushTest`, `WebFirebasePushTest` in Chrome)
- Browser: overlapping token requests mint once and a failed one is not handed out again; a subscription
  with another key is deleted and unsubscribed before `getToken`, one with the configured key is kept; a
  push is foreground exactly when the page is visible; a ready provider is the page's tap router and the
  tap carries the checked URL, an unconfigured one is not; no config, key or worker, or an unpinned SDK
  URL, reads unconfigured; the bundled SDK is the default.
- Passes `PushProviderContract` over a recording bridge on jvm, Android host and iOS simulator.
- Unconfigured (no config file) and desktop: `verifyUnavailable` — every call answers, nothing
  throws, an unconfigured bridge is never called beyond `configured()`.
- A token request with no answer (simulator without APNs) is `Transient` after 30 s, not a hang;
  an unknown permission word reads as denied.
- A permission query with no answer is no permission (`knownPermission()` null) after `statusTimeout` (5 s), and a
  late answer goes to `permissionAnswers`; the prompt waits without a limit. With a bound `SystemPermissions` the
  permission is the layer's, with the layer's limit.
- The launch notification tapped before Kotlin started reaches the first collector once.

## Android bridge on the JVM (`AndroidFirebasePushBridgeTest`, Robolectric, API 34 and 32)
- A tray-tap intent becomes one `PushMessage` with only the app's data keys (`google.*`, `gcm.*`,
  `from`, `collapse_key` dropped) and opens its link through a real `PushController`; the same intent
  never opens twice; an intent without a message id is not a tap.
- Channels are created with their name and importance (`low` / `default` / `high`).
- A notification arriving while an activity is started is posted on its `group` channel with title
  and body, and its `PendingIntent` round-trips back to an `Opened` message; in the background nothing
  is posted by the app; `Silent` posts nothing.
- Through the layer: the layer's prompt activity is started from the resumed activity, asks
  `POST_NOTIFICATIONS`, a grant reaches the provider; a first refusal with rationale reads
  `NotDetermined`, a second `Denied`, after which no prompt is started; without a resumed activity the
  request answers `notDetermined` at once; below Android 13 no prompt and enabled reads `granted`; the
  bridge alone never prompts.

## What is not proven here (device only)
- Browser: the real Firebase web SDK (the bundled chunk is built, not executed, by the tests) and a real FCM web token, delivery to a real browser, the browser's
  permission prompt from a real tap (iOS requires it inside the home-screen app), iOS dropping a
  subscription over days.
- Real FCM: token minting and rotation, delivery by Google Play services, the system's own tray
  rendering of a background notification and its launch intent, the prompt's UI, notification
  settings changed by the person; `FirebaseApp` configured from a real `google-services.json`. No
  emulator image on the build host (R15): "not run".
- The Swift bridge: compiled by the reference app against the pinned `firebase-ios-sdk`; the
  simulator walk proves taps and foreground delivery, not a real APNs/FCM token.

## What not to do
- No cinterop, SwiftPM import or CocoaPods block here (ruling K3).
- Never log a token; bridge errors are descriptions.
