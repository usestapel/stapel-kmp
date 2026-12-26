---
level: minor
modules: [stapel-runtime, stapel-session, stapel-push, stapel-audio-platform, stapel-cache-room, stapel-analytics, stapel-lint-rules]
---
An app that runs the Stapel lint gets a new rule, `StapelRawDirectory`: a direct `filesDir`, `noBackupFilesDir`,
`getDatabasePath(`, `getExternalFilesDir(`, Application Support or Documents lookup fails; use the seam below or
suppress it with a reason.

What the SDK keeps on the device stays out of device backups and transfers unless it is a plain preference
(docs/device-storage.md has the table and the rule).

- `stapel-runtime`: `deviceOnlyDirectory(…)` (Android `noBackupFilesDir/<name>`; iOS `Application Support/<name>`,
  excluded from backups at every call) and `deviceOnlyStore(…)` / `DeviceOnlyStore`, for an app's own held data too.
- iOS voice recordings are excluded from backups, those already on the device included.
- The iOS installation id moves from `NSUserDefaults` to the device-only store, unchanged.
- The push record and the answers to push offers move from `NSUserDefaults` / `SharedPreferences` to the device-only
  store. Every choice is kept; the registration fingerprint is dropped and the device registers its token again.

Withdrawn: a push choice (off for an account, an offer answered) no longer reaches a new device through a backup. Push
starts there as on any new device.
