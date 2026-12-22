# stapel-notifications — module map

## Provides
- Generated (`src/commonMain/generated`, `stapelGenerateCheck`) from stapel-notifications 0.35.0:
  `NotificationsApi` / `NotificationsApiClient`, models (the device report `DeviceTokenRequest` with
  `permission`/`timezone`/`locale`/`app_version`, preferences: `PreferencesResponse`,
  `CategoryPreferenceItem`, `QuietHoursSetting`, `PatchedPreferencesUpdateRequest`; capabilities; inbox
  read/unread count), per-operation errors, cache keys, the feed pager. `overlay.json` excludes the inbox
  list (`get_notification_inbox`) until its items and direction are documented at the source.
- `di.notificationsModule()`: `NotificationsApi` on the authenticated transport.

## Invariants
- The generated tree equals what the pinned contract generates (drift gate); the contract is
  vendored by `pins sync` with its sha256 in `contracts/notifications/pin.json`.
- Round-trip fixtures of every named example of the contract (`src/commonTest/generated`).

## Seams
- `stapel-notifications-push` (brick adapter): the device registry for stapel-push, the push
  payload types generated from `contracts/notifications/push.json`, mark-read on a tap.

## Not here yet
- Feed and preferences presenters, the notifications brick UI (later slice).
