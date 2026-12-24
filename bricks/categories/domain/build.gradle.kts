// stapel-categories: the category catalogue domain library. `src/commonMain/generated/` is produced by
// stapel-codegen from the pinned contract in contracts/categories/ and is never edited by hand
// (`stapelGenerateCheck` gates it); hand-written code (browse rules, repository, presenters) lives in
// src/commonMain/kotlin.
plugins {
    id("stapel.brick-domain")
}

stapel {
    description = "Category catalogue domain library for Stapel clients: generated API client, browse rules, repository and presenters."
    // Generated packages are held by the documentation ratchet instead of Dokka's zero-undocumented gate.
    ratchetedPackages.add("stapel\\.categories\\.api(\\..*)?")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelWire)
            api(projects.stapelResult)
            api(projects.stapelCache)
            api(projects.stapelMvi)
            implementation(projects.stapelRuntime)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
            implementation(projects.stapelNetwork)
            implementation(projects.stapelConfig)
            implementation(projects.stapelSession)
        }
    }
}

// Generated round-trip fixtures (every named example of the pinned contract).
kotlin.sourceSets.getByName("commonTest").kotlin.srcDir("src/commonTest/generated/kotlin")
