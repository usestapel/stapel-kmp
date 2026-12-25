---
level: minor
modules: [stapel-auth, stapel-auth-ui]
---
Auth: the contract is re-pinned to stapel-auth 0.58.0, and the brick needs a server of that version: `user.contacts_to_confirm` and the capabilities `contact_change` and `contact_proof` are required, so answers of an older server do not decode.

The brick can now send `for_current_account` through a new seam, `OtpSignInIntent.RequestCode(proveForCurrentAccount = true)`, which proves a phone or e-mail for the signed-in account. Sign-in never sends it. A sign-in that removed the account's password says so once before going on (`SignInStep.PasswordRemoved`, strings en and ru; `SignInOutcome.Session.removedCredentials`, `StapelAuth.removedCredentials`). `contactReleasedFromAnotherAccount` is on the outcome, and the capabilities carry `delayedContactChange` and `currentAccountProof`.

Breaking: new cases on `SignInStep` and `SignInEvent`; new constructor parameters on `SignInOutcome.Session`, `AuthCapabilities` and `OtpSignInIntent.RequestCode`; the generated API, models and errors follow the new contract.
