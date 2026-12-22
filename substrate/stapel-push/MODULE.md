# stapel-push — module map

## Provides
- `PushController` (+ `PushDependencies`, `PushOptions`, `PushRouting`, `AskPolicy`, factory
  `PushController(...)`), `PushState`, `Registration`, `PushLinkOpener`.
- Seams: `PushProvider` (provider artifacts), `PushDeviceRegistry` (+ `PushDevice` = the device report,
  `DevicePlatform` incl. `Web`, `DeviceStatus`, `RegistryError` incl. `Rejected`; the brick adapter), `PushRationale` (the app's explanation before the OS prompt),
  `PushOpenListener` (after a tap: the adapter marks the feed row read), `PushStore`
  (`platformPushStore`, `InMemoryPushStore`).
- Model: `PushToken` (redacted `toString`, `fingerprint` = SHA-256 hex, the backend's
  `token_fingerprint`), `PushMessage`, `PushEvent`, `PushPermission`, `ProviderAvailability`,
  `PushError`, `ForegroundPresentation`, `PushChannelSpec`.
- `PushOffers` (+ `PushOffer`, `OfferChoice`, `PushOfferStore`, `platformPushOfferStore`,
  `InMemoryPushOfferStore`): the install-then-push flow (design §3). Web installed from the home screen →
  push at once; installable tab → install after the first meaningful action, then push; iOS Safari tab →
  only the "Add to Home Screen" steps; other browsers and native → push after the first meaningful
  action. Push is offered only with a bound `PushRationale` (it is the sheet), while the provider is ready
  and push is not on, never after an OS refusal. Each offer fires once per process; "not now" (7 days) and
  "don't ask again" are kept per account. Drawn by `stapel-push-ui`'s `StapelPushOfferHost`. Tests:
  `PushOffersTest`.
- Targets: Android, iOS, desktop JVM and the browser (wasmJs: `localStorage` stores).
- `di.pushModule(options)`: `PushController` (created at start), `PushStore`, `PushOffers`; when a
  `SystemPermissions` is bound (`permissionsModule()`), the provider is wrapped with `withPermissions`.
- Permissions layer adapters: `PushProvider.withPermissions(SystemPermissions)` (the provider's
  notification permission read and asked through `stapel-permissions`, kinds `Notifications` /
  `NotificationsProvisional` from `stapel-permissions-notifications`, a dependency: on iOS it links
  UserNotifications and no other kind's framework; everything else the provider's; a provider that is not ready keeps its
  own answers) and `permissionsPushRationale(Permissions, scenario)` (the layer's prompt as the
  rationale: `enable()` continues only when notifications were granted). Tests: `PushPermissionsTest`.

## The device report (what an app supplies)
`PushDevice` carries `token` (null only with `permission = Denied`), `platform`, `installationId`
(`device_id`), `permission` (Provisional is reported as granted by the adapter), `timeZone`, `locale`,
`appVersion`. `pushModule()` fills them from the graph: `TimeZoneProvider` and `LocaleProvider`
(`runtimeModule()`), the app version from `PushOptions(appVersion = …)` or, when null, the bound
`StapelEnvironment.client` as `<appVersion> (<build>)`. A zone the platform does not really know
(`Etc/*`, `GMT+03:00`, the browser's `UTC` fallback, blank) is left out, never sent; a malformed locale
(`und`) too.

## Invariants (each has a test in `PushControllerTest`; the mutations that turn them red are listed in the PR)
- The report is sent on sign-in, on every process start while signed in (no freshness cache survives a
  process), on every return to the foreground (an unchanged report acknowledged less than
  `PushOptions.foregroundRefresh` ago is not repeated; a permission change always is), on every
  time-zone or locale change and on every token rotation. The acknowledged-report key is account +
  installation + session generation + everything the report says; it lives in memory only.
- A report that is not acknowledged (`RegistryError.Failed`, a token error) is retried after
  `PushOptions.retryBackoff` (10 s, 30 s, 2 min), then at the next trigger. `Rejected` is settled: not retried.
- An installation whose OS permission is `Denied` reports itself without a token (`permission = denied`),
  never minting one. A registry that refuses a tokenless report (a server before the device report) is
  `Rejected`: tolerated without a retry; a row it still holds is unregistered so it is not sent to.
- `disable()` turns push off for the signed-in account only, and only after the registry confirmed the
  unregister (a failure leaves the switch on, `Failed`); `enable()` clears it. Other accounts on the
  installation are unaffected.
- The OS prompt is never shown at launch; `enable()` runs the rationale first, a declined rationale
  leaves the one-shot prompt unspent, a grant is reported at once; `AskPolicy.AfterSignIn` is offered
  once per account (`PushRecord.offered`, persisted before anything is shown, latched in memory against a
  second session emission), is provisional on iOS (no prompt), and without a bound `PushRationale` asks
  nothing. A guest session never registers.
- Explicit sign-out: waits for a report in flight, cancels a pending retry, `unregister(installationId)`
  while the bearer is valid (a `stapel-session` `FarewellHook`; also for an installation that only ever
  reported itself denied), then `deleteToken()`. A farewell not followed by the sign-out leaves a working
  controller. Every other session end (expired, revoked, storage lost):
  `deleteToken()` in the `LogoutHook`. The next account on the installation gets a fresh token.
- A 409 for the token: one new token, one retry, then `Failed` (no loop). A token the registry
  reports inactive is replaced. A registration recorded for another account is never reused.
- Permission revoked in the system settings (seen on return to the foreground): reported denied,
  `Blocked`, the choice kept; a re-grant reports the token again.
- Taps: link keys in order, a refused or absent link opens `fallbackUri`; a tap before `attach`
  (the launch notification) is kept and opened exactly once.
- Markers through the app logger (tag `stapel.push`): `stapel.push received <type> fg=<bool>`,
  `stapel.push opened <type> link=<opened|refused|none>`, `stapel.push state <registration>`,
  `stapel.push unavailable <unconfigured|unsupported> (<reason>)`.

## What not to do
- No vendor coordinate or vendor name in this module (Firebase, AppMetrica live in provider artifacts).
- Do not log or persist a `PushToken.value`; compare `fingerprint`.
- Do not ask the OS permission from app start; call `enable()` from a deliberate act.
- Two transactional providers are a wiring error (`pushModule` refuses at graph start).

## Not covered here
- The OS permission prompt itself and delivery are platform behaviour: provider artifacts and the
  owner's device checklist.
- "Open the system settings" for a denied permission: the permissions layer's refusal step
  (`PermissionOutcome.SettingsOpened`), not this module.
