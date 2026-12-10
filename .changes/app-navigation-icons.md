---
level: minor
modules: [stapel-navigation, stapel-navigation-compose]
---
Navigation icons are open to the app: `NavOverrides(icons = setOf(NavIcon("bolt")))` adds the app's own
icon keys next to `NavIcons.all` (the navigator's `resolveNav` accepts them); the app draws them through
its theme's `StapelIconSet`. The manifest still carries keys; any other unknown key is refused as before,
and the refusal names the seam.
