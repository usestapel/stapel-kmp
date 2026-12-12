---
level: minor
modules: [stapel-auth, stapel-auth-ui]
---
Auth: `AuthNavBridge` reopens the screens remembered after an involuntary sign-out only when the same account
signs in again; another account (or a session whose identity is unknown) starts clean. `AuthState.SignedIn` and
`AuthState.Guest` carry `accountId` (the id the session token names, known before the profile is read).
