// stapel-workspaces: the workspaces domain library. `src/commonMain/generated/` is produced by
// stapel-codegen from the pinned contract in contracts/workspaces/ and is never edited by hand
// (`stapelGenerateCheck` gates it); hand-written code (the active workspace, presenters) lives in
// src/commonMain/kotlin.
plugins {
    id("stapel.brick-domain")
}

stapel {
    description = "Workspaces domain library for Stapel clients: generated API client, the active workspace every request carries, and headless presenters."
    // Generated packages are held by the documentation ratchet instead of Dokka's zero-undocumented gate.
    ratchetedPackages.add("stapel\\.workspaces\\.api(\\..*)?")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelWire)
            api(projects.stapelResult)
            api(projects.stapelCache)
            api(projects.stapelMvi)
            implementation(projects.stapelNetwork)
            implementation(projects.stapelSession)
            implementation(projects.stapelRuntime)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
            implementation(projects.stapelCacheSession)
            implementation(projects.stapelConfig)
        }
        jvmTest.dependencies {
            implementation(projects.stapelCacheRoom)
        }
    }
}

// Generated round-trip fixtures (every named example of the pinned contract).
kotlin.sourceSets.getByName("commonTest").kotlin.srcDir("src/commonTest/generated/kotlin")
