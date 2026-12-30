package stapel.conventions

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `scripts/ci-main.sh` stops a push to main while the last completed `ci` run there is red, unless a pushed commit
 * names that run as repaired; a verdict nobody can tell never stops a push. The pre-push hook asks it for main only.
 *
 * The script and the hook run for real over a temporary repository; `gh` is a stand-in.
 */
class CiMainScriptTest {
    private val repoRoot = File(System.getProperty("stapel.repoRoot"))
    private val github = "git@github.com:usestapel/stapel-kmp.git"
    private val zero = "0".repeat(40)

    @TempDir
    lateinit var tmp: File

    private val bin get() = tmp.resolve("bin")
    private val repo get() = tmp.resolve("repo")
    private lateinit var base: String

    @BeforeEach
    fun repository() {
        bin.mkdirs()
        // Everything but gh, which each test brings or leaves out.
        for (tool in listOf("bash", "sh", "git", "sed", "grep", "tr", "head", "mktemp", "rm", "sleep", "cat", "dirname")) {
            val real = System.getenv("PATH").split(':').map { File(it, tool) }.first { it.canExecute() }
            bin.resolve(tool).apply { writeText("#!/bin/sh\nexec '${real.path}' \"\$@\"\n") }.setExecutable(true)
        }
        repo.mkdirs()
        git("init", "-q")
        base = commit("base")
    }

    private fun run(vararg command: String, stdin: String = ""): Pair<Int, String> {
        val p = ProcessBuilder(*command).directory(repo).redirectErrorStream(true).also {
            it.environment()["PATH"] = bin.path
        }.start()
        p.outputStream.use { it.write(stdin.toByteArray()) }
        val out = p.inputStream.bufferedReader().readText().trim()
        check(p.waitFor(60, TimeUnit.SECONDS))
        return p.exitValue() to out
    }

    private fun git(vararg args: String): String {
        val (code, out) = run("${bin.path}/git", "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", *args)
        check(code == 0) { out }
        return out
    }

    private fun commit(message: String): String {
        git("commit", "-q", "--allow-empty", "-m", message)
        return git("rev-parse", "HEAD")
    }

    private fun gh(body: String) = bin.resolve("gh").run {
        writeText("#!/bin/sh\necho \"\$@\" >>'${tmp.path}/asked'\n$body\n")
        setExecutable(true)
    }

    private fun lastRun(conclusion: String, id: String = "77") = gh("echo '$id $conclusion $base https://github.com/x/y/actions/runs/$id'")

    private fun check(tip: String, from: String = base, url: String = github) =
        run("${bin.path}/bash", File(repoRoot, "scripts/ci-main.sh").path, "check", url, from, tip)

    private fun assertNotKnown(result: Pair<Int, String>) {
        assertEquals(0, result.first, result.second)
        assertTrue(result.second.startsWith("ci on main: not known") && result.second.lines().size == 1, result.second)
    }

    @Test
    fun `a green main lets the push go on and is named`() {
        lastRun("success")
        val (code, out) = check(commit("work"))
        assertEquals(0, code, out)
        assertTrue("green (run 77" in out, out)
        val asked = tmp.resolve("asked").readText()
        assertTrue("--repo usestapel/stapel-kmp" in asked && "--workflow ci.yml --branch main --event push --status completed" in asked, asked)
    }

    @Test
    fun `a red main refuses the push and names the run`() {
        for (red in listOf("failure", "timed_out", "startup_failure")) {
            lastRun(red)
            val (code, out) = check(commit("work"))
            assertEquals(1, code, "$red: $out")
            assertTrue("REFUSING" in out && "Ci-Repair: 77" in out, out)
        }
    }

    @Test
    fun `the repair of that run passes from any pushed commit`() {
        lastRun("failure")
        commit("fix\n\nCi-Repair: 77")
        val (code, out) = check(commit("more"))
        assertEquals(0, code, out)
        assertTrue("RED" in out && "its repair" in out, out)
    }

    @Test
    fun `a line for another run, in the subject's prose or outside the pushed range is no repair`() {
        lastRun("failure")
        assertEquals(1, check(commit("fix\n\nCi-Repair: 7")).first, "another run")
        assertEquals(1, check(commit("fix, see Ci-Repair: 77")).first, "prose")
        val pushed = commit("fix\n\nCi-Repair: 77")
        assertEquals(1, check(commit("later"), from = pushed).first, "already pushed")
    }

    @Test
    fun `an unreadable base leaves the tip's own message`() {
        lastRun("failure")
        val repair = commit("fix\n\nCi-Repair: 77")
        assertEquals(0, check(repair, from = zero).first)
        assertEquals(1, check(commit("later"), from = zero).first)
    }

    @Test
    fun `a verdict nobody can tell is one line and the push goes on`() {
        val tip = commit("work")
        assertNotKnown(check(tip))
        gh("echo 'error connecting to api.github.com' >&2\nexit 1")
        assertNotKnown(check(tip))
        gh("true")
        assertNotKnown(check(tip))
        gh("echo '<html>'")
        assertNotKnown(check(tip))
        lastRun("cancelled")
        assertNotKnown(check(tip))
        lastRun("failure")
        assertNotKnown(check(tip, url = "/srv/git/stapel-kmp.git"))
    }

    @Test
    fun `an answer that does not come is not waited for`() {
        gh("sleep 45\necho '77 failure $base url'")
        val tip = commit("work")
        val started = System.nanoTime()
        assertNotKnown(check(tip))
        val seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)
        assertTrue(seconds < 20, "$seconds s")
    }

    @Test
    fun `the pre-push hook asks for a push to main only`() {
        lastRun("failure")
        File(repoRoot, "scripts").copyRecursively(repo.resolve("scripts"))
        repo.resolve("scripts/ci-main.sh").setExecutable(true)
        // The hook's Apple gate comes after this one; the pushed range is empty of paths, so it asks nothing.
        repo.resolve("scripts/apple-proof.sh").setExecutable(true)
        val tip = commit("work")
        git("update-ref", "refs/remotes/origin/main", base)
        git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/main")
        fun push(sha: String, ref: String) = run(
            "${bin.path}/bash", File(repoRoot, ".githooks/pre-push").path, "origin", github,
            stdin = "refs/heads/x $sha $ref $base\n",
        )
        val (refused, why) = push(tip, "refs/heads/main")
        assertEquals(1, refused, why)
        assertTrue("last completed ci run is RED" in why, why)
        val (passed, out) = push(commit("fix\n\nCi-Repair: 77"), "refs/heads/main")
        assertEquals(0, passed, out)
        tmp.resolve("asked").delete()
        // No remote answers here, so the branch is refused as unverified; the question about main is not put.
        push(tip, "refs/heads/feature")
        assertTrue(!tmp.resolve("asked").exists(), "asked for a branch")
    }
}
