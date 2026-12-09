# stapel-lint-gradle-plugin

Runs the Stapel detekt rule set (`stapel-lint-rules`) over every `src/<sourceSet>/kotlin` directory of an
app module, with a ratchet baseline — the same rules and the same runner that gate every stapel-kmp module.

Plugin id: `io.github.usestapel.lint` (version = the train).

```kotlin
plugins { id("io.github.usestapel.lint") }

stapelLint {
    // baseline.set(file("lint-baseline.txt"))          // default
    // config.set(rootProject.file("stapel-lint.yml"))   // default when present: extra exemptions, symbols
}
```

`stapelLint` (part of `check`) fails on a finding the baseline does not hold and on a baseline entry that
no longer occurs; `stapelLintBaseline` rewrites the baseline. detekt (`dev.detekt:detekt-cli`, version pinned
by the plugin, override with `detektVersion`) is resolved from Maven Central at build time. Rules:
[docs/lint.md](../../../docs/lint.md).
