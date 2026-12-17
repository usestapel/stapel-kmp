plugins {
    id("stapel.substrate-ui")
}

stapel {
    description = "Test kit for Stapel UI: test tags on, a recording analytics bound, act/see by interaction identity, scenario coverage lines."
    platformSubject("the scenario coverage file is written where a file system and system properties exist (JVM, Android host tests); iOS and the browser keep it in memory")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelAnalyticsTesting)
            api(libs.compose.ui.test)
        }
    }
}
