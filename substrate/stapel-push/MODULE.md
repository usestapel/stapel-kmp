# stapel-push — module map

## Provides
- `PushController` (+ `PushDependencies`, `PushOptions`, `PushRouting`, `AskPolicy`, factory
  `PushController(...)`), `PushState`, `Registration`, `PushLinkOpener`.
- Seams: `PushProvider` (provider artifacts), `PushDeviceRegistry` (+ `PushDevice` = the device report,
  `DevicePlatform` incl. `Web`, `DeviceStatus`, `RegistryError` incl. `Rejected` and `InvalidField`
  (`ReportField`); the brick adapter), `PushRationale` (the app's explanation before the OS prompt),
  `PushOpenListener` (after a tap: the adapter marks the feed row read), `PushStore`
  (`platformPushStore`, `InMemoryPushStore`; `PushRecord`, `RefusedValue`).
- Model: `PushToken` (redacted `toString`, `fingerprint` = SHA-256 hex, the backend's
  `token_fingerprint`), `PushMessage`, `PushEvent`, `PushPermission`, `ProviderAvailability`,
  `PushError`, `ForegroundPresentation`, `PushChannelSpec`.
- `PushOfferStore` (`platformPushOfferStore`, `InMemoryPushOfferStore`): where `stapel-push-ui`'s
  `PushOffers` (the install-then-push flow) keeps its answers. This artifact does not depend on
  `stapel-pwa`; the flow and its install step live in `stapel-push-ui`.
- Targets: Android, iOS, desktop JVM and the browser (wasmJs: `localStorage`; the record is one JSON value
  under `stapel.push.record`, so a failed write never leaves half of it; tests: `BrowserPushStoreTest`).
- Several processes on one store (a browser's tabs share `localStorage`): the controller reads the record
  again before every decision on it (a report, an offer, `enable()`, `disable()`, a rotation) and writes it
  read-merge-write (`mergeRecord`: account sets take the other writer's entries plus this writer's own adds
  and removes, so an opt-out is dropped only by this process's `enable()`; single values and the
  registration pair are this writer's only when it changed them), through `PushStore.update`: the browser
  store holds the Web Lock `stapel.push.record` around it, so two tabs writing at once take turns (without
  Web Locks, or a lock not granted in 2 s, it runs unlocked, and two writes within the milliseconds
  `localStorage` takes to reach the other tab can lose one). `PushStore.changes` (the browser's `storage`
  event; empty elsewhere) makes another tab's write reach this one at once. The session is explicit
  evidence in the record, `PushRecord.sessionAccount`: a sign-in writes its account, its sign-out clears
  it (never over another account's). A tab whose account the record no longer names (another tab signed
  out, or in as another account; the tabs share the session cookies) is stale and stops: no report, and
  its `enable()`, `disable()`, farewell and session end send nothing and leave the shared token and record
  alone (`enable()` / `disable()` return the state unchanged). The stop is lifted only by this tab's own
  session state moving on, `resume()`, or the record naming this tab's account again (a sign-out and
  sign-in of it in another tab); a stop from this tab's own sign-out is not lifted that way. An opt-out, a take-back, a refusal, a new token and a sign-in of
  the same account never touch the evidence; a record of an earlier build has none and stops nobody. A
  registration whose request was in flight while the evidence changed is not written back: after another
  tab's sign-out its row is unregistered and the token deleted; after another account's sign-in both are
  that account's and stay. Android runs the
  controller in the app's main process (the store's lock is the process's); an iOS extension has its
  own container (`platformPushStore` writes in the app's), so neither shares a record.
  Tests: `PushControllerTest` (the browser-tab cases).
- `PushController.currentPermission()`: the live OS / browser permission (the state's refreshes only at
  start and on return to the foreground).
- An OS that does not say (`PushProvider.knownPermission()` null, `PushState.permissionKnown` false): the last
  known permission stays in the state, nothing is asked, no refusal is reported and nothing is remembered as
  turned off. A wanted report is `Failed` and walks `retryBackoff` (three retries), then waits for the next trigger; a
  registration that stands is left alone on return to the foreground. A late answer
  (`PushProvider.permissionAnswers`) is acted on as it is, without another question. The offer after sign-in is not
  spent on a silence, before its request or inside it (`requestKnownPermission()` null): it is made when the OS
  answers, at most three times per account in a process. What the OS says is applied in the order it was asked: an
  older, slower question never undoes a newer answer. A provider whose OS always answers needs none of these members
  (defaults). A `PushRationale` of the app's own answers `false` for "not now" only; `permissionsPushRationale` also
  tells the controller that the system did not answer.
- `di.pushModule(options)`: `PushController` (created at start), `PushStore`, `PushOfferStore`; when a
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
`StapelEnvironment.client` as `<appVersion> (<build>)`. A zone placeholder (`Etc/Unknown`, `Factory`,
`Unknown`, blank) is left out, never sent; every other zone name is sent (`UTC`, `Etc/GMT-3` too) and one
the server refuses is dropped there; a malformed locale (`und`) is left out too.

## Invariants (each has a test in `PushControllerTest`; the mutations that turn them red are listed in the PR)
- The report is sent on sign-in, on every process start while signed in (no freshness cache survives a
  process), on every return to the foreground (an unchanged report acknowledged less than
  `PushOptions.foregroundRefresh` ago is not repeated; a permission change always is), on every
  time-zone or locale change and on every token rotation. The acknowledged-report key is account +
  installation + session generation + everything the report says; it lives in memory only.
- Failure handling: a transient failure (no answer, 408, 425, 429, 5xx, a token error) is retried after
  `PushOptions.retryBackoff` (10 s, 30 s, 2 min), then at the next trigger; any other refusal
  (`Failed` with a 4xx, a second 409) is retried once at the first step, then waits for the next trigger.
  `Rejected` (a refused token, a tokenless report to a 0.34 server, no device registry: 404/405/410) and
  `NotAllowed` (403) are settled: not retried, and not sent again in this process while the report is
  unchanged (only `enable()` sends it; a drain forgets it, so `resume()` sends too). A new trigger starts the backoff at its first step.
- `InvalidField` (a time zone or locale the server refuses): the field is dropped and the report sent again
  at once (at most three requests); the value is kept in `PushRecord.refusedTimeZone` / `refusedLocale` and
  left out for seven days or until the app version changes.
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
  while the bearer is valid (a `stapel-session` `FarewellHook`; that the token's deletion is owed is stored before it; also for an installation that only ever
  reported itself denied), then `deleteToken()`, and stays drained: no trigger queued behind the farewell
  or arriving later registers anything until the session state shows the session over or a session of
  another generation. Every other session end (expired, revoked, storage lost): `deleteToken()` in the
  `LogoutHook`, drained the same way while the other logout hooks run. A token minted after the farewell
  is always deleted at the session end. The next account on the installation gets a fresh token.
- **A deletion the provider did not confirm** (no network, a timeout, the process ended) is owed: `PushRecord.tokenDeletionOwed`, stored
  before the server or the provider is asked and taken back on the provider's Ok, or by `resume()` (`OwedTokenDeletionTest`). A registration left in the record
  of somebody who is not signed in counts as owed too; in a browser with nobody signed in only when the record names no session, which could be another tab's. With nobody signed in it is asked again at the next
  start, when the network (`PushDependencies.connectivity`, bound by `runtimeModule()`) or the app is back, and by `PushOptions.retryBackoff`. The next person's
  first report does it before anything else, also when that person turned push off: the server hears of the owed sign-outs
  (`SessionManager.settleOwedSignOuts`, 3 s at most, once a session), the token is deleted (2 s at most), and the registration goes on with
  whatever token there is. No sign-in waits for any of it. A token registered for the account that is signed in is never
  deleted for this: then, and after every registration that succeeded, nothing is owed (the server takes the token from the installation's former accounts).
- **A deletion that outlasts its wait** goes on by itself: the platform's call cannot be taken back. It may take a token handed out
  meanwhile with it, so when it lands a new one is minted and reported, once. Until that moment a push for the next person can be lost.
- **What a phone still shows after a sign-out made offline.** The former person's notifications, on the lock screen too, until the
  deletion reaches the provider. While the phone itself has no network nothing arrives; what the provider kept is delivered when the network is back, and
  if the app is not running then, so is everything sent later, until somebody opens the app. The server stops earlier only
  when it hears of the sign-out, and it hears from the same app. Notifications that are already shown stay. Nothing here turns
  the display off on the phone without a network: `unregisterForRemoteNotifications` on iOS and dropping messages in Android's message service are not used yet.
- Every registry request runs as the account it is made for (`CallAccount`): under another account's session it is not sent.
  When another account takes over, the old token is deleted and the new account is registered with a fresh one; the old
  account's row cannot be unregistered any more (its session is gone) and dies with the token.
- A cancelled sign-out: an app that calls `SessionManager.farewell()` itself and then keeps the session (its
  server revoke failed and the person stays signed in) calls `pushController.resume()`; the controller
  reports again at once (the row is registered again). `stapel-session` runs the farewell hooks once per
  session, so a later `logout()` of that same session does not unregister again: the token is deleted
  locally and the server drops the session-bound row on the revoke. `AuthSession.logout()` always goes
  on to the local sign-out and never needs `resume()`.
- Every mutable field of the controller is read and written only under its one operations mutex (the
  retry job is cancelled and replaced under it too), except two thread-safe handles the session end uses
  without it: the generation that ended (no report runs for it) and the report in flight (cancelled).
  `concurrentTriggersAndASignOutLeaveNothingRegistered` drives it from several threads.
- The session end never waits out its hook budget behind a report: it cancels the report in flight and takes
  the lock (waiting at most 500 ms). When the lock holder cannot yield (a report whose own request ended the
  session: `stapel-session` tears down inline inside that request and waits for the hooks), it deletes the
  token at once without the lock and leaves the bookkeeping to run after the report; no report runs for
  the ended session meanwhile. The token deletion is bounded at 2 s, inside the 3 s default hook budget.
- Store format: `PushRecord.optedOut` / `offered` are account sets. The installation-wide boolean opt-out of
  the earlier format (`stapel.push.opted_out`) is read as `installationOptedOut`. When the earlier record
  names the account it was registered for (`registeredAccount`), that account takes it over at load as its
  own opt-out and the key is removed. Otherwise nobody can tell whose it was: it stays on the installation,
  and nothing is reported or offered for any account, until `enable()`. `enable()` is the person turning
  push on for this installation: it clears `installationOptedOut` whether signed in or out, so the next
  account is not silenced by an old choice. Push that was off is never turned on silently.
  `RefusedValue` is stored as printable text (`<epoch ms>|<app version>|<value>`, `%` and `|` escaped).
- On the device (Android, iOS): the record and the offers' answers are two files of the device-only store `stapel-push`,
  in no backup ([docs/device-storage.md](../../docs/device-storage.md)). What an earlier build kept in `SharedPreferences` /
  `NSUserDefaults` moves over on the first read of either store, both together: copied, then removed; every choice is kept, the registration
  fingerprint is dropped, the registered account stays (an installation-wide opt-out is handed to it, and another
  account's leftover token is deleted on it). The next report registers the token again; the registry keeps one row per
  `device_id` and account. Tests: `DeviceOnlyPushStoreTest`, `IosPushStoreTest`, `AndroidPushStoreTest`.
- A store that cannot be read (iOS before the first unlock after a restart; a record in a newer build's format) throws.
  Until it was read once in the process nothing is asked, offered or reported, and `enable()` / `disable()` change nothing
  and answer `Registration.Failed`; it is read again before every decision. After one read, a later failure works on
  what is in memory. An installation id that cannot be read fails the report (retried) or the unregistration.
- One boolean stays in the platform's preferences and travels in a device backup (`PushStore.rememberTurnedOff`):
  push was turned off or refused on a device of this app. No account is in it. A device with that boolean and no record
  starts with `installationOptedOut`: no automatic offer, no provisional authorization, no report and no `PushOffers`
  sheet until `enable()`. Without it a restored device is a new device. Tests: `PushControllerTest`
  (`aNewDeviceWhere…`, `aNewDeviceWithout…`).
- A 409 for the token: one new token, one retry, then `Failed` (no loop). When the deletion lands late, or the platform announces the
  token that follows it, the report is made once more at once; refused again, it goes on with `PushOptions.retryBackoff` only. A token the registry
  reports inactive is replaced. A registration recorded for another account is never reused.
- Permission revoked in the system settings (seen on return to the foreground): reported denied,
  `Blocked`, the choice kept; a re-grant reports the token again.
- Taps: link keys in order, a refused or absent link opens `fallbackUri`; a tap before `attach`
  (the launch notification) is kept and opened exactly once. Every tap reaches the opener, also one whose
  `Opened.here` says the address matched (information only: a browser's address need not follow the app's
  screen); opening the screen already on top is a no-op in the navigator.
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
