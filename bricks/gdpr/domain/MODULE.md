# stapel-gdpr — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.gdpr.api`, `stapel.gdpr.api.model`,
  `stapel.gdpr.api.error`. Inputs: `contracts/gdpr/` (pin to stapel-gdpr 0.10.3, cache plan, ratchet; overlay: only `checks_proof`).
  Regenerate with `./gradlew :stapel-gdpr:stapelGenerate`; `stapelGenerateCheck` fails on any drift.
- **Seams:** the session only through `SessionManager`; what an account signs in with only through `SignInIdentifiers`;
  the token only through `TokenVault`.

## Hand-written (`src/commonMain/kotlin`)

| Package | What |
|---|---|
| `stapel.gdpr` | `AccountClosure`, its states, `ClosureOptions` (addresses, who cancels, the host's confirmation) |
| `stapel.gdpr.error` | `GdprError` |
| `stapel.gdpr.presentation` | `CloseAccountPresenter`, `SignInClosurePresenter` |
| `stapel.gdpr.di` | `gdprModule()` (the only Koin import) |
| `stapel.gdpr.internal` | the engine, the kept records, the three calls |

## Invariants (each has a test)

- A closing belongs to the account the question was asked about: `ClosureRequest` names its session, the call goes out as
  that account or not at all, and another account's sign-in drops the flow. A fresh sign-in of the same account during
  `confirmation` counts as the same person.
- What was asked for is written before the request; the token is written before the session ends. A device that cannot
  write asks for nothing.
- One request per closing: a double tap, a lost answer and a restart ask for the state, never for a second closure. Right
  after a lost answer "no closure runs" proves nothing, the server may still be at it: the record stays, the state is
  `Unconfirmed`, and only a later question (`recheck`, the next start or sign-in) drops it.
- Only an answer that says so is a closure: `grace` and later, or a token. Anything else a wrapper answers is asked about.
- Storage that cannot be read is not empty: nothing is written over it, and nothing is asked for.
- A guest is nobody yet: they are told of a closure and can cancel it. A member never sees another account's.
- The token is kept in a `TokenVault` of its own, outside the account's cache partition, with digests of the account and of
  the names it signs in with, each with its kind (a username keeps its letter case: the auth contract does not say it is
  ignored). It is found by the refused name or by the session that ended, by nothing else.
- The calls that carry the closure token carry no bearer token, and go only to the app's own endpoints. Where the session is
  a cookie the browser sends it along (the transport has no way to leave it out of one call); the server goes by the token.
- The date is `grace_ends_at`; without it no date is shown.
- `deleting` and `deleted` are never told as "erased": cancelling is over, that is all this library says.
- The session ends once, through `SessionManager.logout(generation)`: farewell hooks (push), logout hooks (the cache's wipe),
  the state. An account that signed in over it meanwhile is left alone. `AuthConfig.confirmSignOut` is not asked: the person
  has just confirmed closing the account, and a "no" there would leave a session the server has already ended.
- Nothing here navigates: the sign-in screen appears because the session ended.

## What the host overrides

- `ClosureOptions.addresses`: a wrapper in front of the service (same shapes and error keys).
- `ClosureOptions.cancellation`: `DeviceToken` (default) or `Host(seam)`; with a host no token is kept.
- `ClosureOptions.confirmation`: "confirm it is you", after the person confirmed on the screen.
- `GdprQualifiers.ClosureVault`: another secure storage.

## Known limits

- An answer lost on the way took the token with it (the server gives it once): the closure shows, and cannot be cancelled
  from the device.
- In a browser the token is kept until the page is closed (`ClosureAvailability.Available.cancelOnlyWhileOpen`).
- A phone number is found by its digits: one typed without the country code is not.
- After a closing the sign-in screen shows it until it is dismissed or somebody signs in, on a shared device too.
- An app that binds no `SignInIdentifiers` cancels only from the panel shown right after the closing: dismissed, or the app
  closed, the closure is not found again (`cancelOnlyWhileOpen` says so before the person confirms).
- The generated `ClosureStatusDTO` prints its `closureToken` in `toString()`, and the generator has no way to leave a field
  out: an app that calls `AccountClosure.api` itself must not log that answer. The engine reads its own type, which does not.
- The export of data, the erasure of parts and the requests of people without an account: generated, nothing hand-written.
