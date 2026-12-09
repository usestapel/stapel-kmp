# stapel-ios-permissions-gradle-plugin — module notes

- **The keys live in each kind artifact:** build-logic writes `<properties><stapel.ios.usageDescriptionKeys>`
  into the POM of every `stapel-permissions-<kind>` from `gradle/ios-usage-keys.properties`
  (`A,B` = both, `A|B` = at least one, empty = none); `checkIosUsageKeys` fails a kind module without a line.
  The plugin reads the property through an artifact-resolution query on the POM of each kind it finds; the
  bundled copy of the table is used only for an artifact published before the property existed.
- **The graph:** every resolvable `ios…CompileKlibraries` configuration of the project (override with
  `configurations`); platform variants (`-iosarm64`, …) map to the kind artifact.
- **What it cannot see:** a kind constructed by id without its artifact (`StapelPermissionKindLiteral`
  reports that in source), and whether the sentence in the plist is any good.
