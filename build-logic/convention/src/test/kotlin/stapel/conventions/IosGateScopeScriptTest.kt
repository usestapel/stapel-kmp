package stapel.conventions

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `scripts/ios-gate.sh` does not start beside a Gradle client of its own checkout or beside another running
 * gate; a Gradle build of another checkout does not stop it.
 *
 * The script runs for real from a temporary checkout, with real `ps`, `pgrep` and `lsof` (`/proc` on Linux)
 * over stand-in processes. `uname` answers Linux, so a gate that gets past the check stops at the next line,
 * and `pgrep` is narrowed to the test's own processes: what else runs on the machine is not the subject.
 */
class IosGateScopeScriptTest {
    private val script = File(System.getProperty("stapel.repoRoot"), "scripts/ios-gate.sh")
    private val started = mutableListOf<Process>()

    @TempDir
    lateinit var tmp: File

    private val bin get() = tmp.resolve("bin")
    private val root get() = tmp.resolve("kmp")

    @BeforeEach
    fun checkout() {
        root.resolve("scripts").mkdirs()
        script.copyTo(root.resolve("scripts/ios-gate.sh")).setExecutable(true)
        stub("uname", "echo Linux")
        val pgrep = listOf("/usr/bin/pgrep", "/bin/pgrep").first { File(it).exists() }
        stub(
            "pgrep",
            """
            for pid in ${'$'}($pgrep "${'$'}@"); do
                q=${'$'}pid
                while [ -n "${'$'}q" ] && [ "${'$'}q" -gt 1 ]; do
                    [ "${'$'}q" -ne ${ProcessHandle.current().pid()} ] || { echo "${'$'}pid"; break; }
                    q=${'$'}(ps -o ppid= -p "${'$'}q" | tr -d ' ')
                done
            done
            """.trimIndent(),
        )
    }

    @AfterEach
    fun stop() {
        for (p in started.asReversed()) {
            p.outputStream.close()
            if (!p.waitFor(5, TimeUnit.SECONDS)) {
                p.descendants().forEach { it.destroyForcibly() }
                p.destroyForcibly()
            }
        }
    }

    private fun stub(name: String, body: String) {
        bin.mkdirs()
        bin.resolve(name).apply {
            writeText("#!/bin/sh\n$body\n")
            setExecutable(true)
        }
    }

    private fun dir(path: String) = tmp.resolve(path).apply { mkdirs() }

    private fun start(cwd: File, vararg command: String): Process =
        ProcessBuilder(*command).directory(cwd).redirectErrorStream(true).start().also { started += it }

    /** Returns once the stand-in has printed its first line: its command line is in place. */
    private fun Process.up() = apply { assertEquals("up", inputStream.bufferedReader().readLine()) }

    /** Returns once `ps` shows [process] with ios-gate.sh on its command line. */
    private fun visible(process: Process) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (true) {
            val ps = ProcessBuilder("ps", "-ww", "-o", "command=", "-p", process.pid().toString()).start()
            if ("ios-gate.sh" in ps.inputStream.bufferedReader().readText()) return
            check(process.isAlive && System.nanoTime() < deadline) { "the queued stand-in did not appear" }
            Thread.sleep(50)
        }
    }

    /** A process whose command line is a wrapper JVM's. */
    private fun client(cwd: File, jar: String, vararg args: String): Process = start(
        cwd,
        "bash", "-c", "exec -a \"\$0\" bash -c 'echo up; read -r _; :' x \"\$@\"",
        "/opt/jdk/bin/java", "-Xmx64m", "-Dorg.gradle.appname=gradlew", "-jar", jar, *args,
    ).up()

    private fun wrapperJar(checkout: File) = checkout.resolve("gradle/wrapper/gradle-wrapper.jar").run {
        parentFile.mkdirs()
        createNewFile()
        path
    }

    /** A stand-in ios-gate.sh of another checkout. */
    private fun otherGate(checkout: String, body: String = "echo up\nread -r _"): File =
        dir("$checkout/scripts").resolve("ios-gate.sh").apply {
            writeText("#!/usr/bin/env bash\n$body\n")
            setExecutable(true)
        }.parentFile.parentFile

    private fun gate(vararg command: String = arrayOf("bash", root.resolve("scripts/ios-gate.sh").path)): Pair<Int, String> {
        val p = ProcessBuilder(*command).directory(tmp).redirectErrorStream(true).also {
            it.environment()["PATH"] = bin.path + ":" + System.getenv("PATH")
        }.start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor(120, TimeUnit.SECONDS))
        return p.exitValue() to out
    }

    private fun assertRefused(reason: String, process: Process, result: Pair<Int, String> = gate()) {
        val (code, out) = result
        assertEquals(2, code, out)
        assertTrue(reason in out, out)
        assertTrue(Regex("(?m)^\\s*${process.pid()} ").containsMatchIn(out), "pid ${process.pid()} is not named:\n$out")
    }

    private fun assertStarts(result: Pair<Int, String> = gate()) {
        val (_, out) = result
        assertTrue("needs macOS with Xcode" in out, out)
        assertTrue("another" !in out, out)
    }

    private val clientHere = "another Gradle client is working in this checkout"
    private val otherRunning = "another ios-gate.sh is running"

    @Test
    fun `a second client in this checkout is refused`() {
        assertRefused(clientHere, client(root, wrapperJar(root), "check"))
    }

    @Test
    fun `a client of a nested build of this checkout is refused`() {
        val sample = dir("kmp/samples/shop-mobile")
        assertRefused(clientHere, client(sample, wrapperJar(sample), ":shared:jvmTest"))
    }

    @Test
    fun `the wrapper jar alone places a client in this checkout`() {
        assertRefused(clientHere, client(dir("elsewhere"), wrapperJar(root), "help"))
    }

    @Test
    fun `the working directory alone places a client in this checkout`() {
        assertRefused(clientHere, client(dir("kmp/substrate"), wrapperJar(dir("tools")), "help"))
    }

    @Test
    fun `a project directory in this checkout is refused, in each spelling`() {
        dir("kmp/samples/shop mobile")
        val elsewhere = dir("elsewhere")
        val jar = wrapperJar(dir("tools"))
        for (args in listOf(
            listOf("-p", "../kmp", "check"),
            listOf("-p../kmp", "check"),
            listOf("-p${root.path}/samples/shop mobile", "check"),
            listOf("--project-dir", root.path),
            listOf("--project-dir=${root.path}/samples/shop mobile", "check", "--continue"),
        )) {
            val client = client(elsewhere, jar, *args.toTypedArray())
            assertRefused(clientHere, client)
            client.outputStream.close()
            client.waitFor(10, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `symlinks on either side do not hide this checkout`() {
        val alias = Files.createSymbolicLink(tmp.toPath().resolve("alias"), root.toPath()).toFile()
        val client = client(dir("elsewhere"), wrapperJar(alias), "check")
        assertRefused(clientHere, client)
        assertRefused(clientHere, client, gate("bash", alias.resolve("scripts/ios-gate.sh").path))
    }

    @Test
    fun `a client whose directory is gone counts as this checkout`() {
        val gone = dir("gone")
        val client = client(gone, wrapperJar(dir("tools")), "help")
        gone.delete()
        assertRefused(clientHere, client)
    }

    @Test
    fun `a client of another checkout does not stop the gate`() {
        val other = dir("other")
        dir("other/samples/shop-mobile")
        client(other, wrapperJar(other), "-p", "samples/shop-mobile", "check")
        assertStarts()
    }

    @Test
    fun `a sibling whose name starts like this checkout's is another checkout`() {
        val sibling = dir("kmp-other")
        client(sibling, wrapperJar(sibling), "--project-dir=${sibling.path}", "check")
        assertStarts()
    }

    @Test
    fun `a gate running in another checkout is refused`() {
        val other = otherGate("other")
        assertRefused(otherRunning, start(other, "bash", "scripts/ios-gate.sh", "--only", "ios-floor").up())
    }

    @Test
    fun `a gate running from a path with spaces is refused`() {
        val other = otherGate("my checkouts/kmp")
        assertRefused(otherRunning, start(tmp, "bash", other.resolve("scripts/ios-gate.sh").path).up())
    }

    @Test
    fun `a gate started from above by a relative path with spaces is refused in its own directory`() {
        val body = "cd \"\$(dirname \"\$0\")/..\"\necho up\nread -r _"
        otherGate("my checkouts/kmp", body)
        for ((cwd, path) in listOf(tmp to "my checkouts/kmp", tmp to "./my checkouts/kmp", dir("elsewhere") to "../my checkouts/kmp")) {
            val other = start(cwd, "bash", "$path/scripts/ios-gate.sh").up()
            assertRefused(otherRunning, other)
            other.outputStream.close()
            other.waitFor(10, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `a gate is refused with any shell and shell options`() {
        val other = otherGate("other")
        for (shell in listOf("bash --norc", "bash --noprofile --norc -u", "bash -o pipefail", "bash -euo pipefail", "bash -eu +o posix", "zsh", "/bin/sh -e")) {
            val words = shell.split(' ')
            // The command line is the subject; the process is a bash whatever shell it names.
            val gate = start(other, "bash", "-c", "exec -a \"\$0\" bash \"\$@\"", words[0], *words.drop(1).toTypedArray(), "scripts/ios-gate.sh").up()
            assertRefused(otherRunning, gate)
            gate.outputStream.close()
            gate.waitFor(10, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `a gate queued for the machine lock is not running`() {
        val ran = tmp.resolve("ran")
        val other = otherGate("other", "touch '${ran.path}'\nread -r _")
        val lock = tmp.resolve("machine.lock").path
        // lockf on macOS, flock on Linux: the real queue either way.
        val locker = if (File("/usr/bin/lockf").exists()) listOf("/usr/bin/lockf", "-k", lock) else listOf("flock", lock)
        start(tmp, *(locker + listOf("sh", "-c", "echo up; read -r _")).toTypedArray()).up()
        val queued = start(other, *(locker + "scripts/ios-gate.sh").toTypedArray())
        visible(queued)
        assertStarts()
        assertTrue(queued.isAlive && !ran.exists(), "the queued gate was not waiting")
    }

    @Test
    fun `a gate named by a queueing script is not running`() {
        val other = otherGate("other")
        other.resolve("queue.sh").writeText("echo up\nread -r _\n")
        start(other, "bash", "queue.sh", "scripts/ios-gate.sh").up()
        start(other, "bash", "queue.sh", other.resolve("scripts/ios-gate.sh").path).up()
        assertStarts()
    }

    @Test
    fun `the gate's ancestors are not another gate`() {
        val outer = otherGate("outer", "bash '${root.path}/scripts/ios-gate.sh'\ntrue")
        assertStarts(gate("bash", outer.resolve("scripts/ios-gate.sh").path))
    }
}
