// stapel-tasks: the kanban board domain library. `src/commonMain/generated/` is produced by
// stapel-codegen from the pinned contract in contracts/tasks/ and is never edited by hand
// (`stapelGenerateCheck` gates it); hand-written code (board rules, repository, presenters) lives in
// src/commonMain/kotlin.
plugins {
    id("stapel.brick-domain")
}

stapel {
    description = "Kanban board domain library for Stapel clients: generated API client, board rules, workspace-scoped repository and presenters."
    // Generated packages are held by the documentation ratchet instead of Dokka's zero-undocumented gate.
    ratchetedPackages.add("stapel\\.tasks\\.api(\\..*)?")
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
            implementation(projects.stapelConfig)
            // The tests move between workspaces with the library that does it; test classpaths are not dependency edges.
            implementation(projects.stapelWorkspaces)
            implementation(projects.stapelCacheSession)
        }
    }
}

// Generated round-trip fixtures (every named example of the pinned contract).
kotlin.sourceSets.getByName("commonTest").kotlin.srcDir("src/commonTest/generated/kotlin")
