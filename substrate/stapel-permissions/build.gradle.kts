// stapel-permissions: one layer for every runtime permission — the kinds (an open registry), the status
// as data, scenarios (an entry point with its own texts, icon, cooldowns and purpose), the pure decision
// machine, the persisted prompt state and the controller a feature calls in one line. No Compose, no
// platform code: stapel-permissions-platform asks the systems, stapel-permissions-ui draws the prompt.
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Runtime permissions for Stapel clients: kinds, status as data, per-scenario prompts with their own cooldowns and refusal evolution, a pure decision machine and a one-line request API."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelRuntime)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
