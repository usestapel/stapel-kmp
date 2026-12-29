// stapel-listings: the buyer's side of a classifieds board as a domain library. `src/commonMain/generated/`
// is produced by stapel-codegen from the pinned contract in contracts/listings/ and is never edited by hand
// (`stapelGenerateCheck` gates it); hand-written code (parameters, repository, favourites, presenters)
// lives in src/commonMain/kotlin.
plugins {
    id("stapel.brick-domain")
}

stapel {
    description = "Listings domain library for Stapel clients: generated API client, listing pages, parameters as text, favourites and presenters."
    // Generated packages are held by the documentation ratchet instead of Dokka's zero-undocumented gate.
    ratchetedPackages.add("stapel\\.listings\\.api(\\..*)?")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelWire)
            api(projects.stapelResult)
            api(projects.stapelCache)
            api(projects.stapelMvi)
            api(projects.stapelSession)
            api(projects.stapelImage)
            api(projects.stapelRuntime)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
            implementation(projects.stapelNetwork)
            implementation(projects.stapelConfig)
            // The form of a category as the categories library hands it over, for the test that reads it.
            implementation(projects.stapelCategories)
        }
    }
}

// Generated round-trip fixtures (every named example of the pinned contract).
kotlin.sourceSets.getByName("commonTest").kotlin.srcDir("src/commonTest/generated/kotlin")
