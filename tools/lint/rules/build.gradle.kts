// tools/lint/rules: the Stapel detekt rule set (`stapel-lint-rules`), the Kotlin twin of
// @stapel/eslint-plugin. Published so an app runs the same rules (io.github.usestapel.lint);
// every module of this repository runs it through `checkStapelLint` (build-logic).
plugins {
    id("stapel.lint-rules")
}

stapel {
    description = "detekt rule set enforcing the Stapel canon in Kotlin: tokens, i18n, analytics on interactions, English source, seams, the iOS floor."
}

dependencies {
    compileOnly(libs.detekt.api)
    compileOnly(libs.detekt.cli)
    compileOnly(libs.detekt.tooling)
    testImplementation(libs.detekt.test)
    testImplementation(libs.detekt.cli)
}
