package stapel.conventions

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Rules for `.github/workflows/ci.yml` (automatic) and `ios.yml` (by hand):
 * - every push to main gets a finished verdict: its own concurrency group, never cancelled
 *   (GitHub keeps one pending run per group and cancels the older pending one);
 * - a pull request's newer push still supersedes the older run;
 * - every job of `ci.yml` runs on Linux, has a timeout and no job-level group: nothing automatic waits
 *   for a macOS runner, and every job runs for every commit;
 * - `ios.yml`, which holds the jobs that need Xcode, is started by `workflow_dispatch` only;
 * - `ci-ok` needs exactly the other jobs of `ci.yml`, bar `apple-gate`, which runs for pushes to main only
 *   and fails a range that changes Apple-relevant paths without the proof of scripts/apple-proof.sh;
 * - `ci-ok` (scripts/ci-verdict.sh) is green only when every needed job succeeded, and tells a
 *   superseded commit (a job cancelled before it started, the branch moved on) from a failed one.
 * Each rule is also run against the shape it replaced, which must be caught.
 */
class CiWorkflowTest {
    private val ci = File(System.getProperty("stapel.repoRoot"), ".github/workflows/ci.yml").readText()
    private val ios = File(System.getProperty("stapel.repoRoot"), ".github/workflows/ios.yml").readText()

    private val push1 = mapOf("github.event_name" to "push", "github.ref" to "refs/heads/main", "github.sha" to "aaa")
    private val push2 = push1 + ("github.sha" to "bbb")
    private val pr1 = mapOf("github.event_name" to "pull_request", "github.ref" to "refs/pull/7/merge", "github.sha" to "ccc")
    private val pr2 = pr1 + ("github.sha" to "ddd")

    @Test
    fun `the fast-web job names a Chrome before stapelCheckWeb, whose wasmJs tests fail without one`() {
        val web = job(ci, "fast-web")
        val chrome = web.indexOf("CHROME_BIN=")
        assertTrue(chrome >= 0 && chrome < web.indexOf("stapelCheckWeb"), web)
    }

    @Test
    fun `the fast shards together run all of stapelCheckFast and ci-ok needs both`() {
        assertEquals(emptyList(), fastShardViolations(ci))
    }

    @Test
    fun `a shard that drops a task, a missing web shard or one ci-ok does not wait for is caught`() {
        val dropsMore = ci.replace("stapelCheckFast -x stapelCheckWeb", "stapelCheckFast -x stapelCheckWeb -x checkKotlinAbi")
        assertTrue(fastShardViolations(dropsMore).any { "fast" in it }, "an extra exclusion")
        val webGone = ci.replace("stapelCheckWeb --continue", "wasmJsBrowserTest --continue")
        assertTrue(fastShardViolations(webGone).any { "fast-web" in it }, "the web shard runs something else")
        val notNeeded = ci.replace("needs: [build-logic, fast, fast-web,", "needs: [build-logic, fast,")
        assertTrue(fastShardViolations(notNeeded).any { "ci-ok" in it }, "ci-ok does not wait for fast-web")
    }

    /** The body of job [id]. */
    private fun job(text: String, id: String): String =
        text.substringAfter("\n  $id:\n", "").let { body -> Regex("""(?m)^  [a-z0-9-]+:\n""").find(body)?.let { body.substring(0, it.range.first) } ?: body }

    /** `fast` runs exactly `stapelCheckFast -x stapelCheckWeb`, `fast-web` runs `stapelCheckWeb`, ci-ok needs both. */
    private fun fastShardViolations(text: String): List<String> {
        val out = mutableListOf<String>()
        fun gradleRuns(body: String) = Regex("""(?m)^\s+- run: .*\./gradlew (.*)$""").findAll(body).map { it.groupValues[1] }.toList()
        fun tasks(cmd: String) = cmd.split(' ').filter { it.isNotBlank() && !it.startsWith("\"$") && !it.startsWith("--") }
        val fast = gradleRuns(job(text, "fast")).map(::tasks)
        if (fast != listOf(listOf("stapelCheckFast", "-x", "stapelCheckWeb"))) out += "fast does not run exactly stapelCheckFast -x stapelCheckWeb: $fast"
        val web = gradleRuns(job(text, "fast-web")).map(::tasks)
        if (web != listOf(listOf("stapelCheckWeb"))) out += "fast-web does not run exactly stapelCheckWeb: $web"
        val needs = Regex("""needs: \[(.*)]""").find(job(text, "ci-ok"))?.groupValues?.get(1)?.split(',')?.map { it.trim() }.orEmpty()
        if (!needs.containsAll(listOf("fast", "fast-web"))) out += "ci-ok does not need both fast shards: $needs"
        return out
    }

    @Test
    fun `pushes to main never share a group and are never cancelled`() {
        assertEquals(emptyList(), concurrencyViolations(ci))
    }

    @Test
    fun `the replaced per-ref group is caught`() {
        val old = """
            concurrency:
              group: ci-${'$'}{{ github.ref }}
              cancel-in-progress: ${'$'}{{ github.event_name == 'pull_request' }}
        """.trimIndent()
        assertTrue(concurrencyViolations(old).any { "share" in it })
        val alwaysCancel = """
            concurrency:
              group: ci-${'$'}{{ github.sha }}
              cancel-in-progress: true
        """.trimIndent()
        assertTrue(concurrencyViolations(alwaysCancel).any { "cancel" in it })
    }

    @Test
    fun `every automatic job runs on Linux with a timeout and no job-level group`() {
        assertEquals(emptyList(), automaticJobViolations(ci))
    }

    @Test
    fun `an automatic job on macOS, without a timeout or with a job-level group is caught`() {
        val mac = ci.replaceFirst("runs-on: ubuntu-latest", "runs-on: macos-26")
        assertTrue(automaticJobViolations(mac).any { "not Linux" in it })
        val endless = ci.replaceFirst(Regex("""(?m)^    timeout-minutes: \d+\n"""), "")
        assertTrue(automaticJobViolations(endless).any { "timeout" in it })
        val grouped = ci.replaceFirst("    runs-on: ubuntu-latest\n", "    runs-on: ubuntu-latest\n    concurrency:\n      group: one\n")
        assertTrue(automaticJobViolations(grouped).any { "job-level group" in it })
    }

    @Test
    fun `the jobs that need Xcode are started by hand only`() {
        assertEquals(emptyList(), manualWorkflowViolations(ios))
        assertEquals(
            setOf("ios", "screenshots", "publish-smoke-ios", "sample-ios", "sample-oldest-ios", "ios-bridges"),
            jobs(ios).keys,
        )
    }

    @Test
    fun `an Apple workflow with an automatic trigger is caught`() {
        val onPush = ios.replace("  workflow_dispatch:\n", "  workflow_dispatch:\n  push:\n    branches: [main]\n")
        assertTrue(manualWorkflowViolations(onPush).isNotEmpty())
    }

    @Test
    fun `ci-ok needs exactly the other automatic jobs`() {
        assertEquals(emptyList(), needsViolations(ci))
    }

    @Test
    fun `a job ci-ok does not wait for, or one it waits for that does not run, is caught`() {
        val dropped = ci.replace(", sample, sample-web]", ", sample]")
        assertTrue(needsViolations(dropped).any { "sample-web" in it })
        val phantom = ci.replace(", sample, sample-web]", ", sample, sample-web, ios]")
        assertTrue(needsViolations(phantom).any { "ios" in it })
    }

    @Test
    fun `apple-gate runs for pushes to main only, over the pushed range, outside ci-ok`() {
        val gate = jobs(ci).getValue("apple-gate")
        assertTrue("if: github.event_name == 'push' && github.ref == 'refs/heads/main'" in gate, gate)
        assertTrue("fetch-depth: 0" in gate && "github.event.before" in gate, gate)
        assertTrue("scripts/apple-proof.sh check \"\$BEFORE\" \"\$GITHUB_SHA\"" in gate, gate)
        val needed = ci.replace(", sample, sample-web]", ", sample, sample-web, apple-gate]")
        assertTrue(needsViolations(needed).any { "apple-gate" in it })
    }

    @Test
    fun `the path rule asks for the Apple gate for common and Apple sources, not for the rest`() {
        for (path in listOf("substrate/a/src/commonMain/A.kt", "substrate/a/src/iosMain/A.kt", "ios-bridges/core/A.swift", "gradle/libs.versions.toml", "scripts/ios-gate.sh")) {
            assertEquals(0, appleProof(repoRoot, "relevant", path).second, path)
        }
        for (path in listOf("docs/gates.md", "substrate/a/src/jvmMain/A.kt", "substrate/a/src/wasmJsTest/A.kt", ".github/workflows/ci.yml")) {
            assertEquals(1, appleProof(repoRoot, "relevant", path).second, path)
        }
    }

    @Test
    fun `a range passes with a proof for the tip's tree only`(@TempDir dir: File) {
        fun git(vararg args: String): String {
            val command = listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null")
            val p = ProcessBuilder(command + args).directory(dir).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            check(p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0) { out }
            return out
        }
        fun commit(message: String): String {
            git("add", "-A")
            git("commit", "--allow-empty", "-m", message)
            return git("rev-parse", "HEAD")
        }
        git("init", "-q")
        val base = commit("base")
        File(dir, "a.kt").writeText("one")
        val unproven = commit("change")
        assertEquals(1, appleProof(dir, "check", base, unproven).second, "no proof")
        val proof = "Apple-Gate: ${git("rev-parse", "HEAD^{tree}")} pass skipped=1"
        val proven = commit("gate\n\n$proof")
        assertEquals(0, appleProof(dir, "check", base, proven).second, "proof on the tip")
        File(dir, "a.kt").writeText("two")
        val stale = commit("later change\n\n$proof")
        assertEquals(1, appleProof(dir, "check", base, stale).second, "a proof for another tree")
        assertEquals(1, appleProof(dir, "check", "0".repeat(40), stale).second, "an unreadable range")
    }

    private val repoRoot = File(System.getProperty("stapel.repoRoot"))

    private fun appleProof(dir: File, vararg args: String): Pair<String, Int> {
        val p = ProcessBuilder(listOf("bash", File(repoRoot, "scripts/apple-proof.sh").path) + args)
            .directory(dir).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        check(p.waitFor(30, TimeUnit.SECONDS))
        return out to p.exitValue()
    }

    /** The jobs of a workflow, id to body. */
    private fun jobs(text: String): Map<String, String> {
        val jobsText = text.substringAfter("\njobs:\n")
        val found = Regex("""(?m)^  ([a-z0-9-]+):\n""").findAll(jobsText).toList()
        return found.withIndex().associate { (i, m) ->
            m.groupValues[1] to jobsText.substring(m.range.last + 1, if (i + 1 < found.size) found[i + 1].range.first else jobsText.length)
        }
    }

    private fun automaticJobViolations(text: String): List<String> = jobs(text).flatMap { (id, body) ->
        listOfNotNull(
            "$id runs on a runner that is not Linux".takeUnless { Regex("""(?m)^    runs-on: ubuntu-\S+$""").containsMatchIn(body) },
            "$id has no timeout".takeUnless { Regex("""(?m)^    timeout-minutes: \d+$""").containsMatchIn(body) },
            "$id has a job-level group: it must run for every commit".takeIf { "\n    concurrency:" in "\n$body" },
        )
    }

    /** The `on:` block is `workflow_dispatch` and nothing else. */
    private fun manualWorkflowViolations(text: String): List<String> {
        val triggers = text.substringAfter("\non:\n", "").lineSequence()
            .takeWhile { it.startsWith("  ") || it.isBlank() }
            .filter { it.isNotBlank() }
            .map { it.trim() }
            .toList()
        return if (triggers == listOf("workflow_dispatch:")) emptyList() else listOf("triggers: $triggers")
    }

    private fun needsViolations(text: String): List<String> {
        val all = jobs(text)
        val needs = Regex("""needs: \[(.*)]""").find(all["ci-ok"].orEmpty())?.groupValues?.get(1)?.split(',')?.map { it.trim() }.orEmpty()
        val others = all.keys - "ci-ok" - "apple-gate"
        return (others - needs.toSet()).map { "ci-ok does not need $it" } +
            (needs.toSet() - others).map { "ci-ok needs $it, which is not an automatic job of every commit" }
    }

    @Test
    fun `ci-ok is green only when every job succeeded`() {
        assertEquals("GREEN" to 0, verdict(mapOf("fast" to "success", "ios" to "success")))
        for (bad in listOf("failure", "cancelled", "skipped")) {
            val (out, code) = verdict(mapOf("fast" to "success", "ios" to bad), started = setOf("ios"))
            assertNotEquals(0, code, bad)
            assertTrue(out.startsWith("FAILED"), "$bad: $out")
        }
        assertNotEquals(0, verdict(emptyMap()).second, "no jobs")
    }

    @Test
    fun `a superseded commit is reported superseded, never green`() {
        val needs = mapOf("fast" to "success", "publish-smoke" to "cancelled", "sample" to "skipped")
        val (out, code) = verdict(needs)
        assertNotEquals(0, code)
        assertTrue(out.startsWith("SUPERSEDED by bbb") && "publish-smoke" in out && "sample" in out, out)
    }

    @Test
    fun `a cancelled job is not superseded when it had started, when the commit is still newest, or next to a failure`() {
        val needs = mapOf("fast" to "success", "ios" to "cancelled")
        assertTrue(verdict(needs, started = setOf("ios")).first.startsWith("FAILED"), "started")
        assertTrue(verdict(needs, latest = "aaa").first.startsWith("FAILED"), "newest")
        assertTrue(verdict(needs + ("fast" to "failure")).first.startsWith("FAILED"), "failure")
    }

    @Test
    fun `the replaced grep gate is caught passing a failure`() {
        val old = """echo "${'$'}RESULTS" | grep -v -q -E '"(failure|cancelled|skipped)"' || { echo "a required job did not succeed"; exit 1; }"""
        // toJSON is multi-line, so `grep -v` always finds a line without a bad word.
        val p = ProcessBuilder("bash", "-c", old).redirectErrorStream(true)
            .also { it.environment()["RESULTS"] = "[\n  \"success\",\n  \"failure\"\n]" }.start()
        p.inputStream.readAllBytes()
        check(p.waitFor(30, TimeUnit.SECONDS))
        assertEquals(0, p.exitValue())
    }

    @Test
    fun `ci-ok runs the verdict script with the run's jobs`() {
        val job = ci.substringAfter("\n  ci-ok:")
        assertTrue("scripts/ci-verdict.sh" in job && "actions: read" in job && "set -o pipefail" in job, job)
    }

    /** Runs scripts/ci-verdict.sh; jobs not in [started] were cancelled before a runner took them. */
    private fun verdict(needs: Map<String, String>, started: Set<String> = emptySet(), latest: String = "bbb"): Pair<String, Int> {
        val needsJson = needs.entries.joinToString(",\n", "{\n", "\n}") { "  \"${it.key}\": {\n    \"result\": \"${it.value}\",\n    \"outputs\": {}\n  }" }
        val jobsJson = needs.entries.joinToString(",", "[", "]") { (id, result) ->
            val conclusion = if (result == "skipped") "skipped" else result
            if (id in started) """{"name":"$id (x)","conclusion":"$conclusion","runner_name":"GitHub Actions 1","steps":[{"name":"Set up job"}]}"""
            else """{"name":"$id (x)","conclusion":"$conclusion","runner_name":null,"steps":[]}"""
        }
        val p = ProcessBuilder("bash", File(System.getProperty("stapel.repoRoot"), "scripts/ci-verdict.sh").path)
            .redirectErrorStream(true).also {
                it.environment()["NEEDS"] = if (needs.isEmpty()) "{}" else needsJson
                it.environment()["JOBS"] = jobsJson
                it.environment()["THIS_SHA"] = "aaa"
                it.environment()["LATEST_SHA"] = latest
            }.start()
        val out = p.inputStream.bufferedReader().readText().trim()
        check(p.waitFor(30, TimeUnit.SECONDS))
        return out to p.exitValue()
    }

    private fun concurrencyViolations(text: String): List<String> {
        val block = text.substringAfter("\nconcurrency:", text.substringAfter("concurrency:"))
            .lineSequence().drop(1).takeWhile { it.startsWith("  ") || it.isBlank() }.toList()
        val group = block.first { it.trim().startsWith("group:") }.substringAfter("group:").trim()
        val cancel = block.first { it.trim().startsWith("cancel-in-progress:") }.substringAfter(":").trim()
        val out = mutableListOf<String>()
        if (render(group, push1) == render(group, push2)) out += "two pushes to main share a concurrency group"
        if (render(group, pr1) != render(group, pr2)) out += "two pushes to one pull request do not share a group"
        if (render(group, push1) == render(group, pr1)) out += "a push and a pull request share a group"
        if (render(cancel, push1) != "false") out += "a push to main can be cancelled"
        if (render(cancel, pr1) != "true") out += "a pull request run is not cancelled by a newer push"
        return out
    }

    /** Renders a value with `${{ }}` expressions of the shapes this workflow uses. */
    private fun render(value: String, ctx: Map<String, String>): String =
        Regex("""\$\{\{\s*(.+?)\s*}}""").replace(value) { eval(it.groupValues[1], ctx) }

    /** A context key or a quoted literal. */
    private fun operand(token: String, ctx: Map<String, String>): String =
        if (token.startsWith("'") && token.endsWith("'")) token.trim('\'') else ctx.getValue(token)

    private fun eval(expr: String, ctx: Map<String, String>): String {
        Regex("""^(\S+) == '([^']*)' && (\S+) \|\| (\S+)$""").matchEntire(expr)?.let { m ->
            val (lhs, lit, a, b) = m.destructured
            return if (ctx.getValue(lhs) == lit) operand(a, ctx) else operand(b, ctx)
        }
        Regex("""^(\S+) == '([^']*)'$""").matchEntire(expr)?.let { m ->
            return (ctx.getValue(m.groupValues[1]) == m.groupValues[2]).toString()
        }
        return ctx[expr] ?: error("unsupported expression in ci.yml concurrency: $expr")
    }
}
