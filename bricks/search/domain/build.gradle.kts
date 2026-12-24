// stapel-search: the listing search domain library. `src/commonMain/generated/` is produced by
// stapel-codegen from the pinned contract in contracts/search/ and is never edited by hand
// (`stapelGenerateCheck` gates it); hand-written code (query state, facet rules, repository, presenters)
// lives in src/commonMain/kotlin.
plugins {
    id("stapel.brick-domain")
}

stapel {
    description = "Listing search domain library for Stapel clients: generated API client, query state with its address form, facet rules, repository and presenters."
    // Generated packages are held by the documentation ratchet instead of Dokka's zero-undocumented gate.
    ratchetedPackages.add("stapel\\.search\\.api(\\..*)?")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelWire)
            api(projects.stapelResult)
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
