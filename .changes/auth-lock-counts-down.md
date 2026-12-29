---
level: patch
modules: [stapel-auth, stapel-auth-ui]
---
Auth: "Sign-in is paused" counts its wait down and then offers "Try again", which asks for another code for the same address.
The presenter counts: `OtpSignInState.Locked.retryIn` (new, null when the end is unknown) reaches zero, and from then on
`OtpSignInIntent.Resend` (`SignInEvent.Resend`) works. `LockedState.retryIn == Duration.ZERO` means "now"; a screen reader hears it once.
The `clock` of `AuthSignIn` is not read any more: every wait goes by the clock of `StapelAuth`.
Recompile what calls the constructor or `copy` of `OtpSignInState.Locked`: its JVM signature changed. New test tag `AuthTestTags.LOCKED_RETRY`.
