# stapel-push-testing — module map

## Provides
- `FakePushProvider`, `pushMessage(...)`, `FakeDeviceRegistry` (share one `journal` list to assert
  the order of provider and registry calls; `reports` holds every device report; tokenless denied
  reports per the backend's rules; `legacy = true` answers as a registry before the device report;
  `nextRegisterFailures`, `failure`, `transportFailure()`, `clientFailure()`, `noRegistry()` script
  refusals; `refusedTimeZones` / `refusedLocales` refuse a field as `InvalidField`; `gate` holds a report
  in flight).
- `FakePushProvider.silent` / `answerLate()`: an OS that does not answer the permission query, and its late answer.
- `PushProviderHarness` + `PushProviderContract.verify` (ready provider: identity, permission after
  grant, stable token, delete → new token, rotation reported, events kept until collected, taps as
  `Opened`) and `verifyUnavailable` (unconfigured/unsupported answers everything without throwing).

## Invariants
- The fakes pass the contract; a provider that keeps its token after `deleteToken()` or throws when
  unconfigured fails it (`FakesContractTest`).

## What not to do
- Never a main dependency of a library.
