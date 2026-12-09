// The app lint plugin: `plugins { id("io.github.usestapel.lint") }` runs the Stapel rule set
// (stapel-lint-rules, the same rules every module of stapel-kmp runs) over every Kotlin source set of the
// project with a ratchet baseline: `stapelLint` (part of `check`) and `stapelLintBaseline`. detekt is
// resolved at the app's build time (version pinned in this jar), so no POM of ours names it.
plugins {
    id("stapel.gradle-plugin")
}

stapel {
    description = "Gradle plugin running the Stapel detekt rule set over an app's Kotlin sources, with a ratchet baseline."
    pluginImplementationClass.set("stapel.tools.lint.gradle.StapelLintPlugin")
}

dependencies {
    testImplementation(gradleTestKit())
}

// What the plugin resolves at the app's build time: the rule set at this train version, detekt at the catalog's.
val pluginProperties = tasks.register("generateStapelLintProperties") {
    val out = layout.buildDirectory.dir("generated/stapelLintProperties")
    val values = mapOf("group" to project.group.toString(), "version" to project.version.toString(), "detekt" to libs.versions.detekt.get())
    inputs.properties(values)
    outputs.dir(out)
    doLast {
        val f = out.get().asFile.resolve("stapel/lint/plugin.properties")
        f.parentFile.mkdirs()
        f.writeText(values.entries.sortedBy { it.key }.joinToString("") { "${it.key}=${it.value}\n" })
    }
}
sourceSets.named("main") { resources.srcDir(pluginProperties) }

val rulesJar = configurations.create("stapelLintRulesForTest") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies { rulesJar(projects.tools.lint.rules) }

tasks.withType<Test>().configureEach {
    dependsOn(rulesJar)
    systemProperty("stapel.testkitHome", providers.systemProperty("user.home").map { "$it/.gradle/stapel-testkit" }.get())
    systemProperty("stapel.lint.rulesClasspath", rulesJar.asPath)
}
