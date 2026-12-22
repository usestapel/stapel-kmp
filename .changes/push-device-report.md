---
level: minor
modules: [stapel-push, stapel-push-testing, stapel-notifications, stapel-notifications-push, stapel-push-firebase]
---
Push: the device report. `PushDevice` carries `permission`, `timeZone`, `locale` and `appVersion`, and a
null `token` for an installation whose permission is denied; `DevicePlatform.Web`; `RegistryError.Rejected`
(settled). `PushController` reports on sign-in, every start, every return to the foreground, every
permission/time-zone/locale change and every rotation, retries an unacknowledged report with backoff
(`PushOptions.retryBackoff`), waits for a report in flight before the sign-out's unregister (by
installation id), offers `AskPolicy.AfterSignIn` once per account and never without a rationale, and turns
push off per account only after the server unregistered (`PushRecord.optedOut`/`offered` are account sets).
Failure handling follows the web client: a transient failure walks the backoff, any other refusal is
retried once at the first step, `Rejected` (now also 404/405/410: no device registry) and `NotAllowed` are
settled for the process; a time zone or locale the server refuses comes back as
`RegistryError.InvalidField`, and the controller drops it, resends at once and leaves the value out for
seven days or until the app version changes (`PushRecord.refusedTimeZone`/`refusedLocale`). The time-zone
filter drops only placeholders (`Etc/Unknown`, `Factory`, `Unknown`, blank). After a farewell the
controller stays drained until the session is over; an app whose sign-out did not go on calls
`PushController.resume()`.

Breaking (source and binary; nothing here was released):
- `PushDevice.token` is nullable (`PushToken?`); `PushDevice` has new constructor parameters
  (`permission`, `timeZone`, `locale`, `appVersion`), so the old JVM constructor is gone.
- `PushRecord.optedOut` changed from `Boolean` to `Set<String>` (accounts); `PushRecord` gained `offered`,
  `installationOptedOut`, `refusedTimeZone`, `refusedLocale`; the old JVM constructor is gone.
- `PushOptions` gained `appVersion`, `retryBackoff`, `foregroundRefresh`; `PushDependencies` gained
  `timeZone`, `locale`, `clock`: their old JVM constructors are gone.
- `PushController` gained `resume()`: every implementation of the interface must add it.
- `PushDeviceRegistry` implementations: a refused time zone or locale is now answered with
  `RegistryError.InvalidField` instead of being dropped and resent by the registry itself.
- New enum and sealed members break an exhaustive `when` over them: `DevicePlatform.Web`,
  `RegistryError.Rejected`, `RegistryError.InvalidField`.
- Store format: the platform store's keys changed (`stapel.push.opted_out_accounts`, `offered_accounts`,
  `refused_time_zone`, `refused_locale`). The earlier boolean `stapel.push.opted_out` is migrated: an
  installation that had push off stays off. When the earlier record names the account it was registered
  for, that account takes the opt-out over and the old key is removed; otherwise the opt-out stays on the
  installation (nothing reported or offered, for any account) until `enable()`.

The notifications contract is pinned to stapel-notifications 0.35.2 (preferences, capabilities, the
device report, the inbox list; both lists page with `PageDirection`, which replaces
`GetNotificationFeedDirection` in stapel-notifications: a breaking rename); `NotificationsPushRegistry` sends the new fields,
names a refused time zone or locale (`InvalidField`), and settles a 0.34 server's refusal of a tokenless
report and a server without the device registry.
