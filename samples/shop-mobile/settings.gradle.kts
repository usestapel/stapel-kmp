// shop-mobile: the reference app, built the way the stapel-tools KMP emitter builds a generated app.
// A SEPARATE Gradle build: stapel artifacts, the version catalog and the two Gradle plugins come by Maven
// coordinates from the staging repository (default, ../../build/staging-repo after
// `./gradlew publishAllPublicationsToStagingRepository` at the repository root) or mavenLocal
// (-Pstapel.repo=local). Nothing here reads stapel-kmp's build-logic.
val stapelGroup = "io.github.usestapel"
val stapelVersion: String = providers.gradleProperty("stapel.version").get()
val stapelRepo: String = providers.gradleProperty("stapel.repo").getOrElse("staging")

pluginManagement {
    val group = "io.github.usestapel"
    repositories {
        if (providers.gradleProperty("stapel.repo").getOrElse("staging") == "local") {
            mavenLocal { content { includeGroupAndSubgroups(group) } }
        } else {
            maven {
                name = "stapelStaging"
                url = uri(file("../../build/staging-repo"))
                content { includeGroupAndSubgroups(group) }
            }
        }
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        if (stapelRepo == "local") {
            mavenLocal { content { includeGroupAndSubgroups(stapelGroup) } }
        } else {
            maven {
                name = "stapelStaging"
                url = uri(file("../../build/staging-repo"))
                content { includeGroupAndSubgroups(stapelGroup) }
            }
        }
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral { content { excludeGroupAndSubgroups(stapelGroup) } }
        // The web build's toolchain: the Kotlin Gradle plugin resolves Node.js, Yarn and binaryen as Ivy modules
        // from their release pages (the root build script turns the plugin's own repositories off).
        exclusiveContent {
            forRepository {
                ivy("https://nodejs.org/dist") {
                    name = "Node.js distributions"
                    patternLayout { artifact("v[revision]/[artifact](-v[revision]-[classifier]).[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("org.nodejs", "node") }
        }
        exclusiveContent {
            forRepository {
                ivy("https://github.com/yarnpkg/yarn/releases/download") {
                    name = "Yarn distributions"
                    patternLayout { artifact("v[revision]/[artifact](-v[revision]).[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("com.yarnpkg", "yarn") }
        }
        exclusiveContent {
            forRepository {
                ivy("https://github.com/WebAssembly/binaryen/releases/download") {
                    name = "binaryen distributions"
                    patternLayout { artifact("version_[revision]/binaryen-version_[revision]-[classifier].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("com.github.webassembly", "binaryen") }
        }
    }
    versionCatalogs {
        create("libs") { from("$stapelGroup:stapel-catalog:$stapelVersion") }
    }
}

rootProject.name = "shop-mobile"

include(":androidApp")
include(":desktopApp")
include(":shared")
include(":webApp")
