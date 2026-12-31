# stapel-auth — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.auth.api` (`AuthApi`,
  `AuthApiClient`, `AuthUrls`, `AuthKeys`, `AuthInvalidation`, `AuthContract`, pagers),
  `stapel.auth.api.model`, `stapel.auth.api.error`; `api-names.lock.json` (name lock) and
  `codegen-report.json` (diagnostics behind the ratchet). Inputs: `contracts/auth/` (pin, vendored
  contract, overlay, cache plan, ratchet). Regenerate with `./gradlew :stapel-auth:stapelGenerate`;
  `stapelGenerateCheck` (part of `check`) fails on any drift.
- **Seam:** the wire is reached only through `AuthApi`; transports implement `stapel.wire.ApiTransport`.
- **Hand-written code** (repositories, presenters, mapping to domain types) goes to `src/commonMain/kotlin`
  and never edits generated files; a contract gap is fixed at the source or, interim, in
  `contracts/auth/overlay.json` (budgeted: one entry, `checks_proof`, the operations that take a proof).

## Hand-written (`src/commonMain/kotlin`)

| Package | What |
|---|---|
| `stapel.auth` | `StapelAuth` façade (api, session, capabilities, account, devices, stepUp), `AuthConfig`, `GuestPolicy` |
| `stapel.auth.model` | domain types (`AuthUser`, `SignInOutcome`, `AuthCapabilities`, `SessionDevice`, …); DTOs never reach screens |
| `stapel.auth.error` | `AuthError` (a `StapelError`) with the typed `AuthErrorReason` flows branch on |
| `stapel.auth.session` | `AuthSession` (identity state, guest, promotion/merge, sign-out reasons), `AuthTokenRefresher` (the `stapel-session` refresh seam), `StepUpController` (the `stapel-network` `VerificationHandler`) |
| `stapel.auth.repo` | `CapabilitiesRepository` (app-scoped, cache-first), `AccountRepository` (`/me/`, user partition, SWR), `SessionsRepository` (user partition, memory only, online-only revocations) |
| `stapel.auth.presentation` | presenters: method chooser, OTP (e-mail/phone), password sign-in, password registration, guest, sign-out (+ everywhere), sessions/devices, set password, login challenge; the shared `ChallengeStep` tail (TOTP, forced password change) |
| `stapel.auth.platform` | seams only in v0: `ExternalUserAgent`, `PasskeyAuthenticator`, `NativeIdentityProvider`; `AuthPlatform.completable` |
| `stapel.auth.di` | `authModule()` (the only Koin import) |
| `stapel.auth.internal` | DTO → domain mapping (one file) |

## Invariants (each has a test that fails when broken)

- The refresher uses the BARE transport and maps `refresh_revoked`/`token_revoked` → Revoked,
  `refresh_invalid`/`refresh_not_provided` → Expired, `account_disabled` → AccountDisabled, any other 401
  (`user_not_found`: a deleted account does not come back) → Unknown; anything that is not a 401 is Transient (never a sign-out).
- A method the client cannot complete (passkey, OAuth, magic link, SSO, QR in v0) is never offered,
  even when the server enables it and an adapter is present.
- Resend is ignored while the cooldown (from capabilities) runs; one request after it. From `Locked` it asks for another code
  once `retryIn` is zero (counted down like `resendIn`), and is ignored before.
- A refused sign-in or a pending challenge writes no tokens; an expired challenge is refused locally.
- `logout()` refreshes first when the access token is past expiry, then runs the session's farewell
  hooks (`SessionManager.farewell()`: push unregister, …) while the bearer is valid — the server
  logout blacklists the access token — bounded by `SessionConfig.farewellTimeout`, a failing or hanging
  hook never blocking; then sends the current refresh token, and clears locally whatever the server
  answers. All of it runs inside `SessionManager.signingOut`, so a refresh refused on the way ends the session as a sign-out,
  and what a session that expired while the person was asked had kept is deleted (`GivenUpWorkTest`). It is the sign-out of the account that was signed in when it was called: once another one has taken over it stops
  with `LocalOnly`, and neither that account's cookies nor its device registration is touched (`CookieAuthTest`) (`SessionTest`; on the wire: stapel-notifications-e2e E-1/E-4).
- Cookie sessions (the web). `AuthTokenRefresher.cookieStatus()` is the one place that asks whose session the browser
  holds (`GET /jwt/status/`); another endpoint replaces it there. `AuthState.Undetermined` (no verdict yet) is never
  signed out: `ensureGuest()` mints nothing in it (nor while a stored sign-in cannot be read, `Erasure.Unknown`), `recheck()` asks at once. It is asked again by itself after no answer, 408,
  429 and 5xx; after any other answer (and a 200 this client cannot read) five times, then once per return of the
  person or the network, and by `recheck()`.
  A refresh answered `error.403.refresh_origin_unproven` ends the session as `Expired`, unsent work kept; any other 403,
  `error.403.forbidden` included, ends nothing.
  `logout()` always calls the server, with
  or without a local session, and repeats a failed call once. When both fail the cookies are still in the browser:
  `LogoutResult.NotErased`; the next load finishes the sign-out before it signs anybody in (`stapel-session`, rule 18).
  A code request or a code check refused with `error.409.email_taken`, `error.409.phone_taken` or
  `error.403.change_requires_current` asks whose session it is: a member's session ends the flow as `Done` with
  `AuthEffect.SignedIn`, none leaves the refusal. Password registration is left out: it answers `*_taken` to
  everybody. Another account in the cookies: `SessionChange.SignedOut(AccountChanged)`, then `SessionChange.Switched`.
  Limit: when only the access cookie is alive, a guest is recognised only if the deployment's profile presenter sends
  `is_anonymous`; otherwise it reads as a member without a user until that cookie expires (`CookieAuthTest`).
- Already signed in (auth 0.58). `error.409.already_signed_in` on a one-time-code request or check ends the flow in
  `OtpSignInState.AlreadySignedIn(user)`, in any session mode; `user` is for showing only (the session's own, else
  `GET /me/`, else null) and nothing is adopted until `ContinueSignedIn`; `SignOut` asks `AuthConfig.confirmSignOut`, logs out
  and returns to the form, or stays when the app said no.
  A server that does not answer it behaves as above.
- **What a sign-out answers** (`SignOutOutcomeTest`). `RevokedOnServer` and `LocalOnly`: nothing is left on the device that signs anybody in.
  After `LocalOnly` the ended session's refresh token stays in the platform's secure storage, for revoking only (`docs/device-storage.md`), and
  the server's call is repeated when the network is back, also by a later start, with the ended pair in the body over the bare transport
  (`AuthTokenRefresher.revoke`); the server ends the session of that token and no other. `NotErased` and `MayReturn`: the device
  still holds the sign-in, and `AuthState.SignedOut.erasure` says so, also at the next start. Tell the person;
  `stapel-auth-ui` does.
- **One way out.** Every sign-out a person asks the library's presenters or screens for is `StapelAuth.signOut()`:
  `AuthConfig.confirmSignOut` first (the app's question about unsent data), then `logout()` of the account that was asked about.
- A sign-in as another account over a live session (`SignInOverSessionTest`): `SignedOut(previous, AccountChanged)`, `SignedIn(next)`;
  a guest's upgrade stays `Merged` / `Promoted` alone.
- **Whose data a guest's becomes** (`GuestMergeTest`). `SessionChange.Merged(fromGuestId, into)` is sent only when the server's
  answer to this sign-in has the status `MERGED`, the session is a bearer's, and the guest is still the one that asked and was
  named by its session; an app moves a guest's data on the device by this event and by no other. The server says it for a code
  by e-mail or phone. It does not say it for a password, or after a TOTP step (`TOTP_REQUIRED` and the answer after it are silent, also when it did merge).
  **With cookie sessions it is never sent**: the answer does not name the guest, another front end may have replaced the cookies
  before the request, and a sign-in names no account (`X-Stapel-Expected-Account`), for the server would refuse it whenever the
  guest's session is over (`ProofOfItsAccountTest`). Otherwise another id is a change of person: `SignedOut(guest, AccountChanged)`, `SignedIn(next)`, and the guest's data stays the guest's. The
  same id is `Promoted`. When another tab's sign-in owns the cookies there is `Switched` alone. An event lost to the end of the
  process is not repeated, and a merge whose answer was lost, or whose second step was abandoned, is never told.
- `AuthState` never pairs one account's id with another's profile. When
  another tab's sign-in turned out to own the cookies, the outcome is that account's session (`SignInKind.LoggedIn`), or the
  error of reading its profile.
- Proving a contact for the current account. A host's settings screen drives `OtpSignInPresenter` with
  `RequestCode(channel, identifier, proveForCurrentAccount = true)`: the request, its resend and the check carry
  `for_current_account: true`, refusals are shown as the server says them (none is read as "you are signed in"), and
  `Done` carries `SignInKind.Modified`. Without a signed-in account (a guest is not one) the server answers
  `error.401.sign_in_required` (`AuthErrorReason.Unauthenticated`). A sign-in form never sends the field: absent,
  not false, so that an expired access is refreshed rather than read as signed out. Check
  `AuthCapabilities.currentAccountProof` first: a server without it ignores the field. There is no screen for this.
  The proof is the account's that was signed in at `RequestCode`: the request, the resend and the check are made as it
  (`CallAccount`) or not at all, and end as `Unauthenticated` once somebody else is signed in. With nobody signed in nothing is sent
  (`ProofOfItsAccountTest`).
- `AlreadySignedIn.user` in a browser is whoever the cookies are, read for showing only: the session does not change until the
  person chooses. That takes `authModule()`; a `StapelAuth` built by hand asks through the session's client.
- What a sign-in removed or released. `credentials_removed` and `contact_released_from_another_account` are sent once.
  They are on `SignInOutcome.Session` and are kept in `StapelAuth.removedCredentials` and `StapelAuth.releasedContact`
  until `acknowledge()`. Each account's unread notices are a `local` entry of its cache partition: back after a restart
  (with a durable cache store and `CacheSessionBinding`, which `sessionModule` apps have), never shown to another
  account, kept when another account takes over, gone when the session ends (`PendingNoticesTest`).
- `AuthUser.contactsToConfirm` (`user.contacts_to_confirm`): kinds only; a contact of that kind is added again.
- Setting a password. `SetPasswordPresenter` proves it with a code to a verified contact (`password/change/otp/…`), so it
  works without an old password. It refuses where `AuthCapabilities.passwordManagement` is false, and sends each call as
  the account that started it or not at all (`SetPasswordTest`, `PendingNoticesTest`).
- **Server floor: auth 0.58.** The contract requires `user.contacts_to_confirm` and the capabilities
  `contact_change` and `contact_proof`, and a generated model does not decode an answer without a required field, so
  neither sign-in nor the method list works against an older server (`ContactProofTest`).
- No auth mutation is offline-queued; the profile and the sessions list live in the account's cache
  partition, which `CacheSessionBinding` wipes on every session end (e2e D-6).

## Not here (v0) — stated, not hidden

- Multi-account slots / account switch, `ElevationSource`, a non-secret key-value store (not in the
  substrate): single active session; the user snapshot is re-read from `/me/` after a cold start
  (`AuthState.SignedIn(user = null)` until then).
- OAuth, magic link, SSO, passkeys, QR, biometrics: seams only (ruling R14).
- Password reset, password change by the old password, TOTP setup, MFA enrolment, contact change, security log:
  later slices. Closing the account is `stapel-gdpr`; this library only says what an account signs in with
  (`SignInIdentifiers`, bound by `authModule()`). `ChallengeStep.MfaEnrollRequired` is a dead-end state ("finish on the web").
- Step-up covers code factors only; there is no UI sheet yet.
## Backend facts the contract does not state (found by the e2e suite)

See `bricks/auth/e2e/README.md`.
