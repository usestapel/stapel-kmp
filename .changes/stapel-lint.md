---
level: minor
modules: [stapel-lint-rules, stapel-lint-gradle-plugin, stapel-ios-permissions-gradle-plugin, stapel-permissions-notifications, stapel-permissions-microphone, stapel-permissions-camera, stapel-permissions-photos, stapel-permissions-location, stapel-permissions-contacts, stapel-permissions-calendar, stapel-permissions-bluetooth, stapel-permissions-motion, stapel-permissions-tracking]
---
New: `stapel-lint-rules`, the Stapel detekt rule set (the Kotlin twin of `@stapel/eslint-plugin`), and the
`io.github.usestapel.lint` Gradle plugin that runs it in an app with a per-module ratchet baseline
(`stapelLint`, `stapelLintBaseline`). New: `io.github.usestapel.ios-permissions`, which fails an iOS app's
build when a `stapel-permissions-<kind>` on its graph needs an `Info.plist` usage-description key the app
lacks (`checkIosPermissionKeys`). The permission kind artifacts' POMs now carry
`stapel.ios.usageDescriptionKeys`. `kmp-registry.json` gains `lint` and `iosPermissions` blocks for the
scaffold. See docs/lint.md.
