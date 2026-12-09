package stapel.tools.lint

import dev.detekt.api.Config
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import dev.detekt.test.TestConfig
import dev.detekt.test.lint
import dev.detekt.test.utils.compileForTest
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/** Main-source path every test file lives at unless it names its own. */
const val MAIN = "/repo/bricks/chat/ui/src/commonMain/kotlin/stapel/chat/ui/Screen.kt"

private val ROOT: Path = Files.createTempDirectory("stapel-lint-test")
private val counter = AtomicInteger()

/**
 * Lints [code] as the file at [path] (written under a temporary root, so path globs see the directories:
 * an in-memory test file keeps only its name).
 */
fun Rule.lintAt(code: String, path: String = MAIN): List<Finding> {
    // A fresh directory per call: the file system cache keys files by path.
    val file = ROOT.resolve("${counter.incrementAndGet()}/${path.removePrefix("/")}")
    Files.createDirectories(file.parent)
    Files.writeString(file, code.trimIndent())
    return lint(compileForTest(file))
}

/** Subjects (the backticked head of each message) of [findings]. */
fun subjects(findings: List<Finding>): List<String> = findings.map { it.message.substringAfter('`').substringBefore('`') }

/** A config with the given rule properties. */
fun config(vararg pairs: Pair<String, Any>): Config = TestConfig(*pairs)
