// stapel-chat: the chat domain library. `src/commonMain/generated/` is produced by stapel-codegen from
// the pinned contract in contracts/chat/ and is never edited by hand (`stapelGenerateCheck` gates it);
// hand-written code (the thread store, repositories over the cache and the realtime stream, the outbox,
// presenters) lives in src/commonMain/kotlin.
plugins {
    id("stapel.brick-domain")
}

stapel {
    description = "Chat domain library for Stapel clients: generated API client, models and errors, conversation and thread repositories over the cache and the realtime stream, an offline outbox, and presenters."
    // Generated packages are held by the documentation ratchet (R11) instead of Dokka's zero-undocumented gate.
    ratchetedPackages.add("stapel\\.chat\\.api(\\..*)?")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelWire)
            api(projects.stapelImage)
            api(projects.stapelAudio)
            api(projects.stapelResult)
            api(projects.stapelCache)
            api(projects.stapelMvi)
            api(projects.stapelRealtime)
            api(projects.stapelRuntime)
            implementation(projects.stapelSession)
            implementation(projects.stapelNetwork)
            implementation(projects.stapelConfig)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
            implementation(projects.stapelRealtimeTesting)
            implementation(projects.stapelCacheSession)
        }
    }
}

// Generated round-trip fixtures (every named example of the pinned contract).
kotlin.sourceSets.getByName("commonTest").kotlin.srcDir("src/commonTest/generated/kotlin")
