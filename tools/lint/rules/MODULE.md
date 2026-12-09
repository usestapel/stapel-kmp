# stapel-lint-rules — module notes

- **One rule per file** in `stapel.tools.lint.rules`, each extending `StapelRule` (path exemptions from
  configuration: `exemptPaths` replaces a rule's defaults, `extraExemptPaths` adds a project's). A finding's
  message starts with its subject in backticks: the ratchet keys findings by rule, file and subject, never by
  line.
- **Data, not code:** predefined permission kinds, the iOS post-floor denylist, interaction sites and
  handlers, seam imports/calls are configuration lists with defaults in the rule and in
  `src/main/resources/stapel/lint/detekt.yml`; a project extends them in its overlay
  (stapel-kmp: `gradle/stapel-lint.yml`).
- **PSI only.** detekt's type resolution exists for JVM and Android compilations only; common and iOS source
  sets are analysed without types, so every rule matches names, not resolved symbols (limits per rule in
  docs/lint.md).
- **The runner** `stapel.tools.lint.cli.StapelLint` runs detekt in-process (only this rule set) and applies
  the baseline ratchet (`lint-baseline.txt`: new findings and stale entries both fail). detekt is
  `compileOnly`: the build that runs the lint puts `dev.detekt:detekt-cli` on the classpath; no POM of ours
  names a detekt pre-release.
- **Not linted by itself** (its tests hold the very words the rules report).
