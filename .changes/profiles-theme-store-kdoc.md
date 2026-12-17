---
level: patch
modules: [stapel-profiles-ui]
---
`ProfileThemePreferenceStore.preference` and `set` carry their own KDoc (the Dokka gate fails on members whose
documentation lives only on an interface in another module).
