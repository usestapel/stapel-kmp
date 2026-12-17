# stapel-runtime — module map

Rank 1 substrate: `stapel-result`, `stapel-di`, coroutines.

## Seams

| Seam | Implemented by | Consumed by |
|---|---|---|
| `PlatformContext` | the app (`PlatformContext(application)` on Android, `PlatformContext()` elsewhere); Android code reads `PlatformContext.application` | every platform factory |
| `StapelDispatchers`, `Clock`, `IdGenerator` | `defaultDispatchers()`, `systemClock()`, `randomIdGenerator()`; tests: `stapel-testing` | network, session, cache |
| `LocaleProvider` | `platformLocaleProvider` | `Accept-Language`, error text, UI |
| `TimeZoneProvider` | `platformTimeZoneProvider` | formatters |
| `AppLifecycle` | `platformAppLifecycle` | cache polling, realtime |
| `Connectivity` | `platformConnectivity` | network (feeds `reportReachable/Unreachable`, short-circuits on `Offline`), cache |
| `StapelLogger`, `StapelTelemetry` | `platformLogger`, apps | everything |
| `Analytics` | `stapel-analytics` (not bound here) | flow machines |
| `Tracking`, `EventCatalog` (`Events.kt`) | each module's catalogue object (`ShellEvents`, `AuthUiEvents`, …) | `stapel-ui` specs, `tracked` and `stapel.ui.interaction`; apps' `AnalyticsOptions.registry` |

## Interaction identity (`Events.kt`)

- `Tracking.id` is the element's identity and its test tag: `StapelEvent` → its name; `TrackedEvent` →
  `name` or `name#key`; `Mark` → `name` or `name#key`; `FlowStep(flowId, mark)` and
  `Untracked(mark, UntrackedReason)` → the mark's; the deprecated `FlowStep(flowId)` / `Untracked("…")` and
  the library sentinels (`Untracked.unmarked`, internal) → null (untagged).
- `EventCatalog.event(…)` and `EventCatalog.mark(name, description)` share the grammar
  `[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){2,5}`, the `<area>.` prefix and one namespace; an event never declares
  the prop `kind` (`KIND_PROP`, the seam's). `registry` lists events only (marks record nothing).
- Props are typed (`StapelEvent.propSpecs`; table below): a seam prop is a fact from a closed set, never free
  text. The deprecated `"name" to "description"` form declares free text, does not compile and has no
  automatic replacement: a value outside the chosen type is dropped at run time, so each prop's type is
  chosen from what its values really are.
- `.at(key)`: `[A-Za-z0-9_-]{1,64}`. The key is never sent: an event that needs it on the wire declares a
  prop. `stableKey(raw)` turns an opaque, high-entropy id that is personal or not key-shaped (a session token id, a
  UUID) into one (16 hex characters, FNV-1a 64, unsalted). High-entropy ids only: a phone number, an e-mail or a
  small or sequential id is brute-forced back from its hash in seconds, so it never goes into a tag;
  `stableKey` reports such an input (all digits, phone-shaped, contains `@`; a test kit throws).
- `Analytics.track(tracking, props, kind)` adds `kind` (an `InteractionKind` wire name) to the props, drops a
  prop the event does not declare or whose value is outside its set, and tells an `InteractionObserver`
  (a test kit) the element's identity before the record.
- **Canon violations** (`Canon.kt`, `CanonViolations`): a malformed or duplicate name, a reserved (`kind`) or
  free-text prop, a bad option, a value outside its set, a malformed key. An app is never crashed: one
  `stapel.canon <subject>: <what>` ERROR line per distinct break (never a value or a key; past 200 distinct
  lines one `further violations suppressed` line, the rest only counted), the offending
  prop dropped or the key replaced by its `stableKey`, the event still declared and recorded. Under a test
  kit (`CanonViolations.strict`, set by `stapel-testing`'s `testEnvironment` and `stapel-ui-testing`'s
  `StapelTestContent`) the same break throws `IllegalArgumentException`.

### Typed props

| `Prop.` | Accepts | For |
|---|---|---|
| `oneOf(d, "a", "b", …)` | exactly the listed options (each `[A-Za-z0-9_.:-]{1,64}`) | a choice made in code: a mode, a source, a section |
| `id(d)` | `[A-Za-z0-9_-]{1,64}` (no dots, no spaces) | an opaque entity id, an enum name, a slug |
| `qualifiedId(d)` | `[a-z][a-z0-9_-]*(\.[a-z0-9_-]+)*`, 1–64 | a destination id `chat.conversations`, a lower-cased string key |
| `languageTag(d)` | `[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*`, at most 35 | a BCP 47 language tag `en`, `pt-BR` |
| `number(d)` | `-?(0\|[1-9][0-9]{0,14})(\.[0-9]{1,6})?` | an index, a count, a speed |
| `boolean(d)` | `true`, `false` | a toggle's new state |

A value outside its prop's type is dropped from the record (one `stapel.canon` line; a test kit throws).
`id` also accepts an all-digit value (a bare phone number passes its shape): never send a person's data
through it.

## Platform actuals

| Seam | Android | iOS | Desktop |
|---|---|---|---|
| lifecycle | started-activity counter, starts `Background` | `UIApplication` notifications (create on main thread) | always `Foreground` |
| connectivity | default-network callback, online only when validated | `NWPathMonitor`, expensive = metered | no observer: reports drive it; an `Offline` mark decays to `Unknown` after 5 s so a sender that refuses to send while offline can recover |
| locale | `Configuration.locales[0]`, `ACTION_LOCALE_CHANGED` | `NSLocale.preferredLanguages`, change notification | `Locale.getDefault()` at start |
| logger | Logcat | `NSLog` | standard error |

The library manifest declares `ACCESS_NETWORK_STATE`.

## Invariants

- Outside this module, substrate code does not read `Dispatchers.*`, `Clock.System`, `Random.Default`
  or the platform locale (G-R1 — **not yet a build gate**: needs a source-scan task in `build-logic`).
- With an OS observer, one failed request never marks the device offline.
- `runtimeModule` does not bind `Analytics` or `StapelTelemetry` (binding a no-op would make the real
  implementation a duplicate binding).

## Not measured

- Android actuals run only on a device (no emulator image on the workstation): compiled, not executed.
- iOS lifecycle needs a running `UIApplication`; not executed in simulator unit tests.
