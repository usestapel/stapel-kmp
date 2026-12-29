---
level: patch
modules: [stapel-auth, stapel-auth-ui]
---
Auth: "Sign-in is paused" counts its wait down and then offers "Try again", which asks for another code for the same address.
`OtpSignInIntent.Resend` (`SignInEvent.Resend`) works from `OtpSignInState.Locked` once `until` has passed;
`LockedState.retryIn == Duration.ZERO` means "now". New test tag `AuthTestTags.LOCKED_RETRY`.
