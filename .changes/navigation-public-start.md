---
level: minor
modules: [stapel-navigation, stapel-app]
---
Navigation: `NavPolicy.publicStart` (`stapelApp { navigation(publicStart = true) }`, off by default): a signed-out user starts on `home` with the public destinations and returns there on sign-out; a protected target still asks to sign in. Sign-in opened from inside a tab now leaves that tab's stack on sign-in. Breaking for compiled code: `NavPolicy`'s constructor and `StapelAppBuilder.navigation` have a new `publicStart` parameter (with a default).
