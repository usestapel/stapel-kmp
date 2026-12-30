---
level: minor
modules: [stapel-tokens-gradle-plugin, stapel-app]
---
The theme an app names is the theme it gets, from the first build on; a brick may have optional parts.

- **A named theme that does not exist now fails the build**, naming the path; it used to give the default theme. If a task
  writes the file, set the theme from its output: `theme.set(writeTheme.flatMap { it.themeFile })`.
- **`stapelTokens.theme` has no default value any more**: a build script that reads it without setting it gets an absent
  value (it was `./stapel.theme.json`); read it with `orNull` or set it.
- **Every app with its own theme** (`stapelTokens { theme.set(…) }`): with the configuration cache on, the first build
  of a clean checkout silently took the library's default theme when a task of the build writes the theme file. The file
  is now looked for when `generateStapelTokens` runs, after the task that writes it.
- An app that names no theme is unchanged: `./stapel.theme.json` if it exists, else the default.
- `kmp-registry.json`: a brick's entry carries the `axes` of its nav manifest (chat is the first); no other field changed.
- A brick may ship an optional side as a part, separate artifacts `stapel-<brick>-<part>` and `stapel-<brick>-<part>-ui` with
  a descriptor of its own (`<Brick><Part>Brick`, key `<brick>-<part>`) installed next to the brick's. The registry lists it
  under `bricks.<brick>.parts`. The first one is the seller's side of `listings`.
