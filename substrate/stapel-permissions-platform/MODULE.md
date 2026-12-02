# stapel-permissions-platform — module map

## Provides
- `PermissionHandler` (one kind: `status(previous)`, `request(previous)`) and `PermissionHandlers`
  (one function per predefined kind; `all(context)`), `platformPermissions(context, handlers)` (the
  `PermissionPlatform`; a kind without a handler is `Unsupported(NoSuchPermission)`, two handlers for
  one kind are refused), `platformPermissionStore(context, dispatchers)` (Android `SharedPreferences`
  `stapel.permissions`, iOS `NSUserDefaults`, desktop memory).
- `di.permissionsModule(handlers)`: `PermissionPromptStore`, `PermissionPlatform` (created at start),
  `SystemPermissions`, `Permissions` (needs `runtimeModule()`).

## What an app declares, per kind

Nothing reaches an app's merged manifest from this library except the prompt activity: a kind whose
permission the app did not declare reads `Misconfigured([...])` (checked against the package's
`requestedPermissions` before every read and request) instead of a prompt that cannot appear.
**Decision: a documented snippet per kind, not per-kind artifacts.** Per-kind artifacts would be
fourteen published modules each carrying one `<uses-permission>` line and the same activity, a
version to keep in step per kind, and they would still not cover the variants an app chooses (fine
or coarse location, which Bluetooth roles); the runtime check names a missing line at the first
read. Modules whose feature needs a permission declare it themselves (`stapel-audio-platform`:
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
- Classes used, all present on iOS 15: `UNUserNotificationCenter`, `AVAudioSession` (the deprecated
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
- **Linking per kind (measured 2026-12-02, `nm -m` / `otool -L` on `stapel-audio-platform`'s simulator
  test binary, which names only the microphone handler).** Avoidable, and avoided: class references.
  The binary imports `AVAudioSession` and `UIApplication` (settings) and no class of any other kind — no
  `CBCentralManager`, `CNContactStore`, `EKEventStore`, `CMMotionActivityManager`, `ATTrackingManager`,
  `PHPhotoLibrary`, `CLLocationManager`, `AVCaptureDevice`, `UNUserNotificationCenter` — because each
  kind is its own handler function and Kotlin/Native drops unreferenced code. Not avoidable in one
  artifact: the load commands. The same binary still links `CoreBluetooth`, `Contacts`, `EventKit`,
  `CoreMotion`, `AppTrackingTransparency`, `Photos`, `CoreLocation`, `UserNotifications` (Kotlin/Native
  adds every platform framework a linked klib imports). Whether App Store Connect's usage-string and
  privacy checks read linked frameworks or referenced symbols is not measured here; an app that must not
  link a framework at all would need per-kind artifacts (one framework each) — an open decision.

## Desktop JVM
No runtime permission API. Microphone and camera on macOS and Windows: `Unsupported(Undetectable)` —
the OS asks on first use per hosting app and silences the input until allowed, the JDK can neither
read nor request it; on Linux `NotNeeded`. Every other kind `NoSuchPermission`, the picker `NotNeeded`.
`openSettings`: macOS `x-apple.systempreferences:com.apple.preference.security?Privacy_<…>` (and the
notifications pane) through `open`; Windows `ms-settings:privacy-microphone|privacy-webcam|privacy-location|notifications`
through `cmd /c start`; Linux → false.

## Proven where
- common (jvm, Android host, iOS simulator): the Android inference tables, the handler platform.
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
  answers the named `Misconfigured` for status and request, without a prompt or a crash; the picker
  `NotNeeded`; settings refuse outside an app; the store round-trips through `NSUserDefaults`. Real
  status reads of configured kinds and every system prompt are app-only (a prompt cannot be answered
  in a unit test): compiled, not proven here.
- Desktop: every kind's answer, the capture-device reasons per OS, the settings commands, the Koin graph.

## What not to do
- Do not declare permissions in this manifest; do not reference an Objective-C class newer than iOS 15.
- Do not create the platform after the first activity resumed (Android would have no host to prompt on).
