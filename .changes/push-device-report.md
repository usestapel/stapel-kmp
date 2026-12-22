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
The notifications contract is pinned to stapel-notifications 0.35.0 (preferences, capabilities, the
device report; the inbox list excluded by overlay); `NotificationsPushRegistry` sends the new fields,
drops a time zone or locale the server refuses and resends, and settles a 0.34 server's refusal of a
tokenless report.
