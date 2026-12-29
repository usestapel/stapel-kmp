---
level: minor
modules: [stapel-runtime, stapel-session, stapel-push, stapel-audio-platform, stapel-cache-room, stapel-analytics, stapel-auth, stapel-push-ui, stapel-lint-rules]
---
An app that runs the Stapel lint gets a new rule, `StapelRawDirectory`: a direct `filesDir`, `noBackupFilesDir`,
`getDatabasePath(`, `getExternalFilesDir(`, Application Support or Documents lookup fails; use the seam below or
suppress it with a reason.

What the SDK keeps on the device stays out of device backups and transfers unless it is a plain preference
(docs/device-storage.md has the table and the rule).

- `stapel-runtime`: `deviceOnlyDirectory(…)` (Android `noBackupFilesDir/<name>`; iOS `Application Support/<name>`,
  excluded from backups at every call) and `deviceOnlyStore(…)` / `DeviceOnlyStore`, for an app's own held data too.
  Names starting with `stapel` are the SDK's and are rejected.
- iOS voice recordings are excluded from backups, those already on the device included.
- The iOS installation id moves from `NSUserDefaults` to the device-only store, unchanged, when `sessionModule()` starts.
- The push record and the answers to push offers move from `NSUserDefaults` / `SharedPreferences` to the device-only
  store. Every choice is kept; the registration fingerprint is dropped and the device registers its token again.
- Until the push store was read once in the process (iOS before the first unlock after a restart) push asks and reports
  nothing. An installation id that cannot be read fails a push report, which is retried; a sign-in goes without the id.
- `PushStore.rememberTurnedOff(off)`, new with a default that does nothing: a store of your own that has a device backup
  implements it to keep the refusal for the next device.
- `AnalyticsOptions.storageNamespace` that is empty, starts or ends with `/`, or has an empty, `.` or `..` part is now
  rejected on Android and iOS.

Withdrawn: the push choices of each account no longer reach a new device through a backup. What travels is one boolean
without an account: push was turned off or refused on a device of this app. With it nothing is asked and nothing is
registered on the new device until the person turns push on. For a person who never opted out explicitly the new device
is new, and with `AskPolicy.AfterSignIn` two effects remain: on iOS notifications are authorized provisionally and arrive
quietly, without a question; on Android where notifications are already granted (12 and older) ordinary, audible pushes
arrive without a question.
