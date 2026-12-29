# stapel-permissions-platform — module map

## Provides
- `PermissionHandler` (one kind: `status(previous)`, `request(previous)`) and `PlatformPermissionKind` (a
  `PermissionKind` that carries its handler: `handler(context)`).
- `platformPermissions(context, handlers = emptyList())` (the `PermissionPlatform`): a
  `PlatformPermissionKind` is answered by its own handler, created on first use and kept per platform;
  `handlers` answer an app's own kinds and override a predefined kind's handler (matched by id; two for one
  kind are refused); any other kind is `Unsupported(NoSuchPermission)`. `platformPermissionStore(context,
  dispatchers)` (Android `SharedPreferences` `stapel.permissions`, iOS `NSUserDefaults`, desktop memory; it travels in a device backup, which is why that
  is fine is in [docs/device-storage.md](../../docs/device-storage.md)).
- `PermissionKind.PhotosPick` (the system picker: `NotNeeded` everywhere, no framework).
- `di.permissionsModule(handlers = { emptyList() })`, or `permissionsModule(statusTimeout) { … }`: `PermissionPromptStore`, `PermissionPlatform`
  (created at start), `SystemPermissions`, `Permissions` (needs `runtimeModule()`).
- For the kind artifacts only (`@InternalStapelApi`): `FixedPermissionHandler`; Android
  `AndroidPermissionHandlers` (the runtime permission handler of every predefined kind, taking the kind
  object); iOS `IosPermissionHandler` (usage-key check, read, ask), `awaitSystemAnswer` / `awaitSystemCallback`,
  `runOnMainQueue`, `IosDelegates`, `isInAppBundle`, `iosMajorVersion`; desktop `DesktopPermissionHandlers`.

## The kinds are artifacts

| Kind (`PermissionKind.…`) | Artifact / package | iOS framework |
|---|---|---|
| `Notifications`, `NotificationsProvisional` | `stapel-permissions-notifications` / `stapel.permissions.notifications` | UserNotifications |
| `Microphone` | `stapel-permissions-microphone` / `stapel.permissions.microphone` | AVFAudio |
| `Camera` | `stapel-permissions-camera` / `stapel.permissions.camera` | AVFoundation |
| `PhotosRead`, `PhotosAdd` | `stapel-permissions-photos` / `stapel.permissions.photos` | Photos |
| `PhotosPick` | this artifact / `stapel.permissions.platform` | none |
| `LocationWhenInUse`, `LocationAlways` | `stapel-permissions-location` / `stapel.permissions.location` | CoreLocation |
| `Contacts` | `stapel-permissions-contacts` / `stapel.permissions.contacts` | Contacts |
| `Calendar` | `stapel-permissions-calendar` / `stapel.permissions.calendar` | EventKit |
| `Bluetooth` | `stapel-permissions-bluetooth` / `stapel.permissions.bluetooth` | CoreBluetooth |
| `Motion` | `stapel-permissions-motion` / `stapel.permissions.motion` | CoreMotion |
| `Tracking` | `stapel-permissions-tracking` / `stapel.permissions.tracking` | AppTrackingTransparency |

Each kind is an extension property on `PermissionKind.Companion` (`import stapel.permissions.camera.Camera`
→ `PermissionKind.Camera`) whose value is a `PlatformPermissionKind`: its `iosMain` holds that kind's
framework code (the only framework the artifact imports), its `androidMain` delegates to
`AndroidPermissionHandlers` here, its `jvmMain` to `DesktopPermissionHandlers`. This artifact's `iosMain`
imports only Foundation, UIKit and darwin.

## What an app declares, per kind

Nothing reaches an app's merged manifest from this library except the prompt activity: a kind whose
permission the app did not declare reads `Misconfigured([...])` (checked against the package's
`requestedPermissions` before every read and request) instead of a prompt that cannot appear.
**Decision: the manifest lines stay the app's (a documented snippet per kind), even though the kinds
are now artifacts.** A kind artifact carrying `<uses-permission>` would still not cover the variants an
app chooses (fine or coarse location, which Bluetooth roles, write access to contacts); the runtime check
names a missing line at the first read. Modules whose feature needs a permission declare it themselves (`stapel-audio-platform`:
`RECORD_AUDIO`, `stapel-push-firebase`: `POST_NOTIFICATIONS`).

| Kind | Android manifest (`<uses-permission android:name="…"/>`) | iOS `Info.plist` key |
|---|---|---|
| notifications (+ provisional) | `android.permission.POST_NOTIFICATIONS` (13+; below: the app's notification switch, no prompt) | none (needs an app bundle) |
| microphone | `android.permission.RECORD_AUDIO` | `NSMicrophoneUsageDescription` |
| camera | `android.permission.CAMERA` | `NSCameraUsageDescription` |
| photos.read | 13+: `READ_MEDIA_IMAGES` and/or `READ_MEDIA_VIDEO` (14+: optionally `READ_MEDIA_VISUAL_USER_SELECTED` → limited); ≤12: `READ_EXTERNAL_STORAGE` (`maxSdkVersion="32"`) | `NSPhotoLibraryUsageDescription` |
| photos.add | ≤9: `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion="28"`); 10+: none | `NSPhotoLibraryAddUsageDescription` |
| photos.pick | none (system picker) | none (PHPicker) |
| location.when_in_use | `ACCESS_FINE_LOCATION` and/or `ACCESS_COARSE_LOCATION` (only coarse → `Approximate`) | `NSLocationWhenInUseUsageDescription` |
| location.always | the above + `ACCESS_BACKGROUND_LOCATION` (10+) | the above + `NSLocationAlwaysAndWhenInUseUsageDescription` |
| contacts | `READ_CONTACTS` (+ `WRITE_CONTACTS` if the app writes) | `NSContactsUsageDescription` |
| calendar | `READ_CALENDAR` and/or `WRITE_CALENDAR` (write only → `WriteOnly`) | iOS 17+: `NSCalendarsFullAccessUsageDescription`; 15–16: `NSCalendarsUsageDescription` (declare both) |
| bluetooth | 12+: `BLUETOOTH_CONNECT` / `BLUETOOTH_SCAN` / `BLUETOOTH_ADVERTISE` (the ones used; granted when all declared ones are); ≤11: install-time, `NotNeeded` (scanning there needs location) | `NSBluetoothAlwaysUsageDescription` |
| motion | 10+: `ACTIVITY_RECOGNITION`; ≤9: `NotNeeded` | `NSMotionUsageDescription` |
| tracking | none (`NoSuchPermission`) | `NSUserTrackingUsageDescription` |

## A system that does not answer a status query

`status` of every kind ends within the status limit (stapel-permissions: 5 s, a setting) with `Unknown`; a
handler, an app's own included, may simply wait. What can be silent:

| | asynchronous, bounded by the limit | synchronous |
|---|---|---|
| iOS | notifications (`getNotificationSettings`) | every other kind: a property read |
| Android | none | every kind: calls to the system service |
| Browser | camera, microphone, geolocation (`permissions.query`) | notifications (`Notification.permission`) |
| Desktop | none | fixed answers |

A synchronous call that blocks holds its thread, and no coroutine limit can end it: read a status off the
main thread where that matters. Inside `request` the reads before and after the prompt keep the limit, the
prompt has none; on iOS a silent system is not asked for a prompt, and after a prompt the person's own answer
stands when the system does not confirm it. The browser's decision timeout (20 s, `BrowserPermissions.kt` rule 5) is about a prompt that
was swiped away, not about a status.

## Android
- The prompt: `StapelPermissionActivity` (transparent, in this manifest) started from the resumed
  activity; the platform must exist before the first activity resumes (the Koin factory creates it
  at start). No activity on screen → no prompt, `prompted = false`, nothing recorded.
- "Never asked" vs "refused for good": `shouldShowRequestPermissionRationale` is false in both, so
  the layer records the system's answer (`androidAnswer`: rationale true after the prompt → may ask
  again; false after an earlier refusal → final; false on the very first prompt → dismissed without a
  choice, may ask again) and the status reads `Denied` only after a recorded final refusal
  (`androidStatus`); a grant forgets it (granted then revoked in the settings → `CanAsk`).
- Notifications granted but switched off in the settings → `Denied`. Background location is asked
  only after the foreground grant (Android 11+ hands the person to the settings page).
- Settings: `ACTION_APPLICATION_DETAILS_SETTINGS` (`package:<id>`); notifications on 8+:
  `ACTION_APP_NOTIFICATION_SETTINGS`.

## iOS
- Classes used by the kind artifacts, all present on iOS 15: `UNUserNotificationCenter`, `AVAudioSession` (the deprecated
  `recordPermission` path; `AVAudioApplication` is iOS 17 and Kotlin/Native imports classes as strong
  symbols, so it would stop the app loading on 15–16), `AVCaptureDevice`, `PHPhotoLibrary` (access
  levels, iOS 14), `CLLocationManager` (instance `authorizationStatus` / `accuracyAuthorization`, iOS
  14), `CNContactStore`, `EKEventStore`, `CBManager` / `CBCentralManager`, `CMMotionActivityManager`,
  `ATTrackingManager` (iOS 14), `UIApplication`. iOS 17's `requestFullAccessToEventsWithCompletion:` is a
  method (dispatched by selector) behind an OS version check; enum values newer than 15 (contacts
  limited, calendar write-only) are plain integers. `UIApplicationOpenNotificationSettingsURLString`
  (iOS 16, a strongly linked constant) is not used: settings open the app's page.
- The usage keys are checked in the bundle's info dictionary before every read and request; missing →
  `Misconfigured(keys)`. Notifications need an app bundle (the notification centre aborts in a bare
  process): no bundle id → `Misconfigured(["CFBundleIdentifier"])`.
- Each kind is asked once per install by iOS; a refusal is `Denied`. Location always after when-in-use:
  `CanAsk` until asked once (the upgrade prompt), then `Denied`.
- **Linking per kind (measured 2026-12-09, `otool -L` / `nm -m`).** Kotlin/Native adds every platform
  framework that a linked klib imports to the link, whether or not the code that uses it is kept; it drops
  unreferenced code, so class references were already per kind, but load commands were not. With one
  artifact per kind (one framework family each) and this artifact importing only Foundation, UIKit and
  darwin, an app links the frameworks of the kinds it depends on and no other.
  - `stapel-audio-platform`'s simulator test binary (names only the microphone). Before: `Foundation`,
    `UIKit`, `UserNotifications`, `AVFAudio`, `AVFoundation`, `AppTrackingTransparency`, `Contacts`,
    `CoreBluetooth`, `CoreLocation`, `CoreMotion`, `EventKit`, `Photos`, `CoreFoundation`, `Security`.
    After: `Foundation`, `UIKit`, `AVFAudio`, `CoreFoundation`, `Security`. Its Objective-C class imports
    are identical before and after (`AVAudioSession`, `AVAudioRecorder`, `AVAudioPlayer`, `UIApplication`
    and Foundation classes).
  - `samples/shop-mobile` (names notifications, the microphone and the picker), the frameworks its static
    Kotlin framework asks the app link for (`LC_LINKER_OPTION` of `Shared.framework.o`). Before, among the
    kind frameworks: `UserNotifications`, `AVFAudio`, `AVFoundation`, `AppTrackingTransparency`,
    `Contacts`, `CoreBluetooth`, `CoreLocation`, `CoreMotion`, `EventKit`, `Photos`. After: none of the
    last eight; the kind frameworks left are
    `UserNotifications` and `AVFAudio` (the rest is Compose, Foundation, networking, and `PhotosUI` from
    the sample's own picker). The app built with `xcodebuild` (simulator) agrees: `otool -L` of its binary
    lists `UserNotifications` and `AVFAudio` and none of the eight.
- **The guarantee: a kind cannot be asked for without its artifact.** `PermissionKind.Bluetooth` exists
  only as an extension declared by `stapel-permissions-bluetooth`: a module that names it without that
  dependency fails to compile (`Unresolved reference 'bluetooth'` on the import, `Unresolved reference
  'Bluetooth'` on the use; checked 2026-12-09 with a scratch file in a module that depends only on the
  microphone artifact, which compiled once the Bluetooth lines were removed). The kind brings its handler,
  so a dependency is also the whole wiring: there is no handler list to forget. What it does not cover: a
  kind built by hand from its id (`PermissionKind("bluetooth")`) is a plain kind with no handler and reads
  `Unsupported(NoSuchPermission)`, and the iOS usage string stays a run-time check (`Misconfigured`).

## Desktop JVM
No runtime permission API. Microphone and camera on macOS and Windows: `Unsupported(Undetectable)` —
the OS asks on first use per hosting app and silences the input until allowed, the JDK can neither
read nor request it; on Linux `NotNeeded`. Every other kind `NoSuchPermission`, the picker `NotNeeded`.
`openSettings`: macOS `x-apple.systempreferences:com.apple.preference.security?Privacy_<…>` (and the
notifications pane) through `open`; Windows `ms-settings:privacy-microphone|privacy-webcam|privacy-location|notifications`
through `cmd /c start`; Linux → false.

## Proven where
- common (jvm, Android host, iOS simulator): the Android inference tables, the handler platform (a
  `PlatformPermissionKind` answered with no handler list and its handler created once; an explicit handler
  overrides it by id; a plain kind without a handler is `NoSuchPermission`; two handlers for one kind fail).
- Android (Robolectric, API 34 and 32): the manifest check (`Misconfigured`), the prompt activity
  started from the resumed activity with exactly the declared permissions, grant, first refusal with
  rationale → `CanAsk` + `MayAskAgain`, second refusal → `Denied` + `Final` and no further prompt, a
  settings grant forgets the refusal, coarse → `Approximate`, partial media → `LimitedSelection`,
  notifications switched off → `Denied`, below 13 no prompt, Bluetooth on 12 asks the declared roles,
  the settings intents. The rationale flag is set on the shadow package manager: what a real device
  answers after a real refusal, the dialog itself and the 11+ background-location hand-off are not run
  (no emulator image). API ≤ 30 paths (Bluetooth install-time, photos ≤ 12) are compiled, not run: no
  Robolectric android-all 30 image is available offline here.
- iOS simulator (the bare test executable, which has no usage strings and no bundle id): every kind
  answers the named `Misconfigured` for status and request, without a prompt or a crash (each kind
  artifact's `iosTest`, with no handler list); here the picker `NotNeeded`, settings refuse outside an
  app, the store round-trips through `NSUserDefaults`. Real
  status reads of configured kinds and every system prompt are app-only (a prompt cannot be answered
  in a unit test): compiled, not proven here.
- Desktop: the capture-device reasons per OS, the settings commands, the Koin graph with no list (each
  kind's answer in its artifact's `jvmTest`).

## What not to do
- Do not declare permissions in this manifest; do not reference an Objective-C class newer than iOS 15.
- Do not create the platform after the first activity resumed (Android would have no host to prompt on).
