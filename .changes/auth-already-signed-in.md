---
level: minor
modules: [stapel-auth, stapel-auth-ui]
---
Auth: a sign-in form refused with `error.409.already_signed_in` now shows who is signed in with "Continue" and "Sign out" (`OtpSignInState.AlreadySignedIn`, `SignInStep.AlreadySignedIn`; strings en and ru) instead of an error. A member sent to the sign-in screen goes back on "Continue". Breaking for exhaustive `when`: new cases on `OtpSignInState`, `OtpSignInIntent`, `SignInStep` and `SignInEvent`.
