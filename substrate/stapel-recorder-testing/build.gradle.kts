// stapel-recorder-testing: a recorder scripted by tests and an in-memory store with failing writes.
// Published so apps depend on it from test source sets; never a main dependency.
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Test kit for stapel-recorder: a scripted fake recorder and an in-memory store whose writes can fail."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelRecorder)
        }
    }
}
