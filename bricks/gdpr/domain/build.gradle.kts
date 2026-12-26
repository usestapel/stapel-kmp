// stapel-gdpr: the gdpr domain library. `src/commonMain/generated/` is produced by stapel-codegen from the
// pinned contract in contracts/gdpr/ and is never edited by hand (`stapelGenerateCheck` gates it);
// hand-written code (closing the account, cancelling, presenters) lives in src/commonMain/kotlin.
plugins {
    id("stapel.brick-domain")
}

stapel {
    description = "GDPR domain library for Stapel clients: generated API client, closing the person's account and cancelling it, and headless presenters."
    // Generated packages are held by the documentation ratchet instead of Dokka's zero-undocumented gate.
    ratchetedPackages.add("stapel\\.gdpr\\.api(\\..*)?")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelWire)
            api(projects.stapelResult)
            api(projects.stapelCache)
            api(projects.stapelMvi)
            implementation(projects.stapelConfig)
            implementation(projects.stapelNetwork)
            implementation(projects.stapelSession)
            implementation(projects.stapelRuntime)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
            implementation(projects.stapelCacheSession)
        }
    }
}

// Generated round-trip fixtures (every named example of the pinned contract).
kotlin.sourceSets.getByName("commonTest").kotlin.srcDir("src/commonTest/generated/kotlin")
