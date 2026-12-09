# stapel-lint-rules

The Stapel rule set for [detekt](https://detekt.dev) 2.x: the Kotlin twin of `@stapel/eslint-plugin`.
Thirteen rules (`StapelRawColor`, `StapelHardcodedText`, `StapelUntrackedInteraction`, …) keep tokens,
i18n, analytics on interactions, English source, the network/storage/socket seams and the iOS floor
honest. Every module of stapel-kmp runs it (`checkStapelLint`); an app runs the same rules through the
`io.github.usestapel.lint` Gradle plugin. Rules, reasons, fixes and suppression: [docs/lint.md](../../../docs/lint.md).

```kotlin
plugins { id("io.github.usestapel.lint") }   // stapelLint in check, stapelLintBaseline
```

Using detekt directly instead: `detektPlugins("io.github.usestapel:stapel-lint-rules:<train>")` with
`config.from(…)` holding the `stapel:` rule set (the defaults are the jar's `stapel/lint/detekt.yml`).
