package stapel.conventions

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `scripts/docs-changed.sh` runs CI's Dokka task for the changed modules and returns its status. The script runs
 * for real in a temporary checkout; `gradlew` is a stand-in that prints its arguments.
 */
class DocsChangedScriptTest {
    private val repoRoot = File(System.getProperty("stapel.repoRoot"))
    private val task = "dokkaGeneratePublicationHtml"

    @TempDir
    lateinit var root: File

    @BeforeEach
    fun checkout() {
        write("scripts/docs-changed.sh", File(repoRoot, "scripts/docs-changed.sh").readText()).setExecutable(true)
        gradlew(0)
        for (module in listOf(
            "substrate/stapel-wire", "capabilities/stapel-captcha", "bricks/chat/domain", "bricks/chat/ui", "bricks/chat/demo",
            "bricks/chat/e2e", "bricks/auth/testing", "bricks/notifications/adapters/push", "bricks/chat/parts/polls/domain",
            "bricks/chat/parts/polls/ui", "bricks/chat/parts/polls/demo", "tools/lint/rules", "tools/codegen/cli", "showcase/web",
        )) {
            write("$module/build.gradle.kts", "")
        }
        git("init", "-q")
        git("add", ".")
        commit()
        git("update-ref", "refs/remotes/origin/main", "HEAD")
    }

    private fun write(path: String, text: String = "changed") = root.resolve(path).apply {
        parentFile.mkdirs()
        writeText(text)
    }

    private fun gradlew(status: Int) = write("gradlew", "#!/bin/sh\necho \"gradlew \$*\"\nexit $status\n").setExecutable(true)

    private fun run(vararg command: String): Pair<Int, String> {
        val p = ProcessBuilder(*command).directory(root).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText().trim()
        check(p.waitFor(60, TimeUnit.SECONDS))
        return p.exitValue() to out
    }

    private fun git(vararg args: String) {
        val (code, out) = run("git", "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", *args)
        check(code == 0) { out }
    }

    private fun commit() = git("commit", "-q", "-m", "x")

    private fun docs(vararg args: String) = run("bash", "scripts/docs-changed.sh", *args)

    private fun tasks(vararg args: String): List<String> = docs("--list", *args).let { (code, out) ->
        assertEquals(0, code, out)
        out.lines().filter { it.isNotEmpty() }
    }

    @Test
    fun `every kind of module is named as in settings`() {
        val named = mapOf(
            "substrate/stapel-wire" to ":stapel-wire",
            "capabilities/stapel-captcha" to ":stapel-captcha",
            "bricks/chat/domain" to ":stapel-chat",
            "bricks/chat/ui" to ":stapel-chat-ui",
            "bricks/auth/testing" to ":stapel-auth-testing",
            "bricks/notifications/adapters/push" to ":stapel-notifications-push",
            "bricks/chat/parts/polls/domain" to ":stapel-chat-polls",
            "bricks/chat/parts/polls/ui" to ":stapel-chat-polls-ui",
            "tools/lint/rules" to ":tools:lint:rules",
        )
        for (dir in named.keys) write("$dir/src/commonMain/kotlin/A.kt")
        assertEquals(named.values.map { "$it:$task" }.sorted(), tasks().sorted())
    }

    @Test
    fun `what has no part in the documentation asks for nothing`() {
        for (path in listOf(
            "bricks/chat/demo/src/commonMain/kotlin/A.kt", "bricks/chat/e2e/src/test/kotlin/A.kt", "bricks/chat/parts/polls/demo/src/commonMain/kotlin/A.kt",
            "tools/codegen/cli/src/main/kotlin/A.kt", "showcase/web/src/wasmJsMain/kotlin/A.kt", "substrate/stapel-wire/src/commonTest/kotlin/A.kt",
            "substrate/stapel-wire/api/jvm/stapel-wire.api", "substrate/stapel-wire/README.md", "docs/gates.md",
            "build-logic/convention/src/test/kotlin/A.kt", "samples/shop-mobile/shared/src/commonMain/kotlin/A.kt",
        )) {
            write(path)
        }
        assertEquals(emptyList(), tasks())
        val (code, out) = docs()
        assertEquals(0, code, out)
        assertTrue("no module" in out && "gradlew" !in out, out)
    }

    @Test
    fun `committed, uncommitted and untracked changes count, a removed module does not`() {
        write("substrate/stapel-wire/src/commonMain/kotlin/A.kt")
        git("add", ".")
        commit()
        write("bricks/chat/ui/build.gradle.kts")
        write("capabilities/stapel-captcha/src/jvmMain/kotlin/A.kt")
        git("rm", "-q", "bricks/chat/domain/build.gradle.kts")
        assertEquals(listOf(":stapel-captcha:$task", ":stapel-chat-ui:$task", ":stapel-wire:$task"), tasks().sorted())
        assertEquals(listOf(":stapel-captcha:$task", ":stapel-chat-ui:$task"), tasks("--base", "HEAD").sorted())
    }

    @Test
    fun `a change to the shared build runs every module`() {
        write("substrate/stapel-wire/src/commonMain/kotlin/A.kt")
        for (path in listOf("gradle/libs.versions.toml", "build-logic/convention/src/main/kotlin/A.kt", "settings.gradle.kts", "build.gradle.kts")) {
            val file = write(path)
            assertEquals(listOf(task), tasks(), path)
            file.delete()
        }
    }

    @Test
    fun `it runs gradle as CI does and fails when gradle fails`() {
        write("substrate/stapel-wire/src/commonMain/kotlin/A.kt")
        val (code, out) = docs("--no-daemon", "--max-workers=2")
        assertEquals(0, code, out)
        assertTrue("gradlew :stapel-wire:$task --continue --no-daemon --max-workers=2" in out, out)
        gradlew(1)
        assertEquals(1, docs().first)
        val job = File(repoRoot, ".github/workflows/ci.yml").readText().substringAfter("\n  docs:").substringBefore("\n  publish-smoke:")
        assertTrue(Regex("""\./gradlew .* $task --continue""").containsMatchIn(job), job)
    }

    @Test
    fun `a base that cannot be read is an error, never nothing changed`() {
        val (code, out) = docs("--base", "no-such-tag")
        assertEquals(2, code, out)
    }

    /** The script knows modules by directory: a family that gets Dokka in a new place must not be passed over. */
    @Test
    fun `every module of this repository is either named or of a family without Dokka`() {
        val withoutDokka = setOf(
            "bom", "catalog", "root", "brick-demo", "brick-e2e", "showcase", "showcase-gallery", "jvm-tool", "gradle-plugin", "web-app", "serialization",
        )
        val family = Regex("""id\("stapel\.([a-z-]+)"\)""")
        val expected = File(repoRoot, ".").walkTopDown()
            .onEnter { it.name == "." || !it.name.startsWith(".") && it.name !in setOf("build", "src", "build-logic", "samples", "templates", "consumer-smoke", "node_modules") }
            .filter { it.name == "build.gradle.kts" }
            .filter { file -> family.findAll(file.readText()).any { it.groupValues[1] !in withoutDokka } }
            .map { it.parentFile.relativeTo(File(repoRoot, ".")).invariantSeparatorsPath }.toList()
        assertTrue(expected.size > 50, "$expected")
        val unnamed = expected.filter { dir ->
            write("$dir/build.gradle.kts")
            val named = tasks("--base", "HEAD").isNotEmpty()
            git("add", ".")
            commit()
            !named
        }
        assertEquals(emptyList(), unnamed)
    }
}
