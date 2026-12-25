---
level: minor
modules: [stapel-auth, stapel-auth-ui]
---
Upgrade:

- New cases for an exhaustive `when`: `SessionsEvent.SetPassword`, `SessionsEvent.Acknowledge`.
- No new required member of a public type. `AuthScreens.SetPassword` and `AuthScreens.AccountNotice` have default bodies.
- `AuthSignIn` no longer produces `SignInStep.PasswordRemoved`: the removed-password and released-contact notices are
  drawn over the sign-in screen by `AuthScreens.AccountNotice`. A replaced `SignIn` screen needs nothing; to restyle the
  notice, replace `AccountNotice`. The step and `SignInEvent.AcknowledgePasswordRemoved` remain for hosts that drive
  `SignInScreen` themselves.
- New defaulted last parameters (binary signatures change, recompile): `AuthUser.contactsToConfirm`,
  `AuthCapabilities.passwordManagement`, `SessionsState.passwordRemoved`, `contactReleased`, `canSetPassword`,
  `contactsToConfirm`.
- A host that removes `AuthSignIn` as soon as a session appears and shows neither `AuthSessions` nor `AuthAccountMenu`
  reads `StapelAuth.releasedContact` as it reads `StapelAuth.removedCredentials`, and calls `acknowledge()`.
- `AuthSessions` makes one `GET /me/` call when it opens.

Auth: the released-contact notice reaches the app (`StapelAuth.releasedContact`) and is shown once. Unread one-time
notices are kept per account across a restart. The security screen lists the contacts to add again, and a password can
be set with a code where the server has password management; the removed-password notice advises it only there.
Password and one-time-code fields are no longer written to the saved instance state.
