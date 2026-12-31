# stapel-runtime — module map

Rank 1 substrate: `stapel-result`, `stapel-di`, coroutines.

## Seams

| Seam | Implemented by | Consumed by |
|---|---|---|
| `PlatformContext` | the app (`PlatformContext(application)` on Android, `PlatformContext()` elsewhere); Android code reads `PlatformContext.application` | every platform factory |
| `StapelDispatchers`, `Clock`, `IdGenerator` | `defaultDispatchers()`, `systemClock()`, `randomIdGenerator()`; tests: `stapel-testing` | network, session, cache |
| `LocaleProvider` | `platformLocaleProvider` | `Accept-Language`, error text, UI |
| `TimeZoneProvider` | `platformTimeZoneProvider` | formatters |
| `AppLifecycle` (`phase`; `returns`: the person came back, in a browser also by the window's `focus`) | `platformAppLifecycle` | cache polling, realtime, the session's identity check |
| `Connectivity` | `platformConnectivity` | network (feeds `reportReachable/Unreachable`, short-circuits on `Offline`), cache |
| `StapelLogger`, `StapelTelemetry` | `platformLogger`, apps | everything |
| `Analytics` | `stapel-analytics` (not bound here) | flow machines |
| `Tracking`, `EventCatalog` (`Events.kt`) | each module's catalogue object (`ShellEvents`, `AuthUiEvents`, …) | `stapel-ui` specs and `tracked`; apps' `AnalyticsOptions.registry` |
| `deviceOnlyDirectory`, `DeviceOnlyStore` (`deviceOnlyStore`): files that no device backup carries; Android and iOS only | `DeviceOnlyStore.android.kt` / `.ios.kt` | cache, analytics, audio, installation id, push; an app's own held data ([docs/device-storage.md](../../docs/device-storage.md)) |

## Platform actuals

| Seam | Android | iOS | Desktop |
|---|---|---|---|
| lifecycle | the started activities, starts `Background`; one started earlier counts from its next pause or resume | `UIApplication` notifications (create on main thread) | always `Foreground` |
| connectivity | default-network callback, online only when validated | `NWPathMonitor`, expensive = metered | no observer: reports drive it; an `Offline` mark decays to `Unknown` after 5 s so a sender that refuses to send while offline can recover |
| locale | `Configuration.locales[0]`, `ACTION_LOCALE_CHANGED` | `NSLocale.preferredLanguages`, change notification | `Locale.getDefault()` at start |
| device-only directory | `noBackupFilesDir/<name>` | `Application Support/<name>`, `NSURLIsExcludedFromBackupKey` set on every call | none |
| logger | Logcat | `NSLog` | standard error |

The library manifest declares `ACCESS_NETWORK_STATE`.

## Invariants

- Only the two `DeviceOnlyStore.<platform>.kt` files look up a persistent directory (`StapelRawDirectory`). The iOS mark
  is on the directory, set at every open and covers its files. A store read that fails throws; it is never "absent"
  (`IosDeviceOnlyStoreTest`, `AndroidDeviceOnlyStoreTest`).
- `CheckedText` (internal API) keeps a text with its SHA-256 (`Sha256`): `wrap` before a write, `read` or `find` after
  one. A changed byte is `Damaged` on every platform, "cannot be read now" stays an exception, and `find` goes on under
  the next key, so a damaged text is never written over (`CheckedTextTest`). Its first line never changes its form.
- The iOS store throws `NotTextException` (internal API, an `IllegalStateException` as before) for bytes that are no
  UTF-8; Android replaces them without a word, which only a checksum notices. The push and session stores treat it as
  any other failed read (`DeviceOnlyPushStoreTest`, `UnreadableMarkTest`).
- `moveToDeviceOnly` (internal API) moves a value out of the preferences: copy, then remove; the new place wins
  (`DeviceOnlyStoreTest`).
- The chosen language stays in the preferences: it may travel in a backup.
- Outside this module, substrate code does not read `Dispatchers.*`, `Clock.System`, `Random.Default`
  or the platform locale (G-R1 — **not yet a build gate**: needs a source-scan task in `build-logic`).
- With an OS observer, one failed request never marks the device offline.
- `runtimeModule` does not bind `Analytics` or `StapelTelemetry` (binding a no-op would make the real
  implementation a duplicate binding).

## Not measured

- Android actuals run only on a device (no emulator image on the workstation): compiled, not executed.
- iOS lifecycle needs a running `UIApplication`; not executed in simulator unit tests.
