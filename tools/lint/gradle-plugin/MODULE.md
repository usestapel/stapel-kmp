# stapel-lint-gradle-plugin — module notes

- Resolves `dev.detekt:detekt-cli:<detekt>` and `<group>:stapel-lint-rules:<train>` into `stapelLintRuntime`
  at the app's build time (both versions are written into the jar's `stapel/lint/plugin.properties` from the
  catalog and the train); the POM carries no detekt coordinate (R1: detekt 2 is a pre-release).
- `rulesClasspath` replaces the rule set coordinate with local files (the TestKit test; a checkout).
- The runner is the rule set's `stapel.tools.lint.cli.StapelLint`, the same entry point build-logic's
  `checkStapelLint` runs, so an app and the libraries are judged identically.
