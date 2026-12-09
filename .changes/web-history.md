---
level: minor
modules: [stapel-navigation-compose, stapel-shell, stapel-app]
---
Browser history for web apps.

- `WebHistory(mode = Hash | Path, basePath)` and `StapelNavHost(webHistory = …)` /
  `ShellConfig(webHistory = …)` (new parameters, off by default; ignored off the web): the address shows the
  top screen's route (or the screen a sign-in wall keeps), each push is a browser entry, browser back is the
  app's back through the back handlers, back at the root leaves the app, forward reopens, a typed address
  opens its screen, and a cold start or reload on a deep address opens its stack. Hash addresses are the
  default mode: they work on static hosting with no server rewrite.
- stapel-app: `navigation(webHistory = WebHistory())` turns it on for an assembled app by default (hash mode;
  null turns it off), so a generated web app has addresses and working back / forward with no code.
