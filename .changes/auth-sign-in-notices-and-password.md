---
level: minor
modules: [stapel-auth, stapel-auth-ui]
---
Upgrade:

- No new required member of a public type. `AuthScreens.SetPassword` and `AuthScreens.AccountNotice` have default bodies.
- New cases for an exhaustive `when`: `SignInStep.ContactReleased`, `SignInStep.SetPassword`,
  `SignInEvent.AcknowledgeContactReleased`, `SignInEvent.ChooseNewPassword`, `SignInEvent.SetPassword`,
  `SessionsEvent.SetPassword`, `SessionsEvent.Acknowledge`.
- New defaulted last parameters (binary signatures change, recompile): `AuthUser.contactsToConfirm`,
  `AuthCapabilities.passwordManagement`, `SignInState.canSetPassword`, `SessionsState.passwordRemoved`,
  `contactReleased`, `canSetPassword`, `contactsToConfirm`.
- A host that removes `AuthSignIn` as soon as a session appears and shows neither `AuthSessions` nor `AuthAccountMenu`
  reads `StapelAuth.releasedContact` as it reads `StapelAuth.removedCredentials`, and calls `acknowledge()`.
- A replaced `SignInScreen` draws the two new steps.

Auth: the released-contact notice reaches the app (`StapelAuth.releasedContact`) and is shown once. Unread one-time
notices are kept per account across a restart. The security screen lists the contacts to add again, and a password can
be set with a code where the server has password management; the removed-password notice advises it only there.
