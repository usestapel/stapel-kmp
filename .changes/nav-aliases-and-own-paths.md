---
level: minor
modules: [stapel-navigation, stapel-navigation-compose, stapel-app]
---
Navigation: `destination(aliases = …)` declares extra link paths, exported in the nav manifest; a link given as an absolute path (`/chat/42`, as a push carries it) opens as the app's own. `checkNavParity` prints each alias as a link the web has no route for. Breaking for compiled code: the non-inline `NavContributionBuilder.destination(…)` has a new `aliases` parameter (with a default).
