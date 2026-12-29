// stapel-kmp settings.
//
// Modules are DISCOVERED, never listed: a directory is a project iff it holds a
// `build.gradle.kts`. A brigade adds a module by creating its directory and
// never edits this file. Naming rule (docs/adding-a-module.md):
//
//   substrate/stapel-<x>/               -> :stapel-<x>
//   capabilities/stapel-<x>/            -> :stapel-<x>
//   bricks/<brick>/domain/              -> :stapel-<brick>
//   bricks/<brick>/ui/                  -> :stapel-<brick>-ui
//   bricks/<brick>/demo/                -> :stapel-<brick>-ui-demo   (never published)
//   bricks/<brick>/e2e/                 -> :stapel-<brick>-e2e       (never published)
//   bricks/<brick>/testing/             -> :stapel-<brick>-testing   (test kit for apps)
//   bricks/<brick>/adapters/<x>/        -> :stapel-<brick>-<x>
//   bricks/<brick>/parts/<part>/domain/ -> :stapel-<brick>-<part>
//   bricks/<brick>/parts/<part>/ui/     -> :stapel-<brick>-<part>-ui
//   bricks/<brick>/parts/<part>/demo/   -> :stapel-<brick>-<part>-ui-demo   (never published)
//   bom/                                -> :stapel-bom
//   catalog/                            -> :stapel-catalog           (published version catalog)
//   tools/<a>/<b>/, showcase/<a>/<b>/   -> :tools:<a>:<b>, :showcase:<a>:<b>
//
// Repositories live only here; a project that declares one fails the build.

pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("com\\.google\\..*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google {
            content {
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("com\\.google\\..*")
            }
        }
        mavenCentral()
        // The wasmJs toolchain: the Kotlin Gradle plugin resolves Node.js, Yarn and binaryen as Ivy
        // modules (`org.nodejs:node`, `com.yarnpkg:yarn`, `com.github.webassembly:binaryen`) from these
        // release pages; build-logic sets its download base URLs to null so it adds no project repository.
        // Each repository serves exactly its one module and nothing else is looked up there.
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
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "stapel-kmp"

fun isProjectDir(dir: File): Boolean = dir.isDirectory && File(dir, "build.gradle.kts").isFile

val includedFrom = mutableMapOf<String, File>()

/** Adds the project [path] at [dir]; two directories deriving one name (a part and an adapter, a part and another brick) fail. */
fun includeAt(path: String, dir: File) {
    includedFrom.put(path, dir)?.let { first ->
        throw GradleException(
            "${dir.relativeTo(rootDir).invariantSeparatorsPath} and ${first.relativeTo(rootDir).invariantSeparatorsPath} " +
                "both derive the module name $path. Rename one of the directories.",
        )
    }
    include(path)
    project(path).projectDir = dir
}

val skipNames = setOf("build", ".gradle", ".kotlin", "src", "schemas", "api")

/**
 * Every module directory below [root], mapped to a nested project path `:<prefix>:<a>:<b>`.
 *
 * The recursion calls `listFiles()` here, never through a standard-library walker (`walkTopDown`): the
 * configuration cache records the directory listings this script makes and none made inside a library,
 * so a module added below [root] would otherwise reuse a cached configuration without it (and the
 * published catalog would miss its plugin alias). Guarded by `SettingsDiscoveryTest`.
 */
fun includeTree(root: File, prefix: String) {
    fun visit(dir: File) {
        dir.listFiles().orEmpty()
            .filter { it.isDirectory && it.name !in skipNames && !it.name.startsWith(".") }
            .sortedBy { it.name }
            .forEach { child ->
                if (isProjectDir(child)) {
                    includeAt(":$prefix:" + child.relativeTo(root).invariantSeparatorsPath.replace('/', ':'), child)
                }
                visit(child)
            }
    }
    if (root.isDirectory) visit(root)
}

// substrate/ and capabilities/: one level, directory name == artifact id.
listOf("substrate", "capabilities").forEach { family ->
    file(family).listFiles().orEmpty().sortedBy { it.name }.filter(::isProjectDir).forEach { dir ->
        require(dir.name.startsWith("stapel-")) {
            "Module directory $family/${dir.name} must be named stapel-<name> (it is the Maven artifact id)."
        }
        includeAt(":${dir.name}", dir)
    }
}

// bricks/<brick>/{domain,ui,demo,e2e,testing,adapters/<x>,parts/<part>/{domain,ui,demo}}
file("bricks").listFiles().orEmpty().sortedBy { it.name }.filter { it.isDirectory }.forEach { brick ->
    val key = brick.name
    require(Regex("[a-z][a-z0-9-]*").matches(key)) { "Brick directory bricks/$key: use lower-case kebab-case." }
    mapOf(
        "domain" to "stapel-$key",
        "ui" to "stapel-$key-ui",
        "demo" to "stapel-$key-ui-demo",
        "e2e" to "stapel-$key-e2e",
        "testing" to "stapel-$key-testing",
    ).forEach { (sub, name) ->
        val dir = File(brick, sub)
        if (isProjectDir(dir)) includeAt(":$name", dir)
    }
    File(brick, "adapters").listFiles().orEmpty().sortedBy { it.name }.filter(::isProjectDir).forEach { dir ->
        includeAt(":stapel-$key-${dir.name}", dir)
    }
    val partKinds = mapOf("domain" to "", "ui" to "-ui", "demo" to "-ui-demo")
    File(brick, "parts").listFiles().orEmpty().sortedBy { it.name }.filter { it.isDirectory }.forEach { part ->
        part.listFiles().orEmpty().sortedBy { it.name }.filter(::isProjectDir).forEach { dir ->
            val suffix = partKinds[dir.name] ?: throw GradleException(
                "bricks/$key/parts/${part.name}/${dir.name}: a part has only ${partKinds.keys.joinToString()} modules.",
            )
            includeAt(":stapel-$key-${part.name}$suffix", dir)
        }
    }
}

if (isProjectDir(file("bom"))) includeAt(":stapel-bom", file("bom"))
if (isProjectDir(file("catalog"))) includeAt(":stapel-catalog", file("catalog"))

includeTree(file("tools"), "tools")
includeTree(file("showcase"), "showcase")
