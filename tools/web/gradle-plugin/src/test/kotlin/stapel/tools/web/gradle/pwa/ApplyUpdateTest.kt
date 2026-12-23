package stapel.tools.web.gradle.pwa

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `applyUpdate()` of the page script, run in Node (on the PATH) against a stand-in page with a waiting worker: what the
 * page does until `controllerchange`. Whether Chromium then switches is the shop sample's `webSmoke`.
 */
class ApplyUpdateTest {
    private val harness = """
        const fs = require('fs');
        const vm = require('vm');
        const log = [];
        let now = 0;
        let timers = [];
        const changed = [];
        const container = {
          controller: { postMessage: () => {} },
          addEventListener: (type, handler) => { if (type === 'controllerchange') changed.push(handler); },
          register: () => Promise.resolve({ scope: 'https://app.test/app/', waiting: { postMessage: (m) => log.push(m.type) }, addEventListener: () => {} }),
        };
        const sandbox = {
          URL: URL,
          Date: { now: () => now },
          navigator: { serviceWorker: container, userAgent: 'test' },
          location: { href: 'https://app.test/app/news/7', origin: 'https://app.test', reload: () => log.push('reload@' + now) },
          document: {
            createElement: (tag) => ({ remove() { log.push('remove'); }, tag: tag }),
            documentElement: { appendChild: (e) => log.push(e.tag + ' ' + e.src + (e.hidden ? ' hidden' : '') + '@' + now) },
          },
          addEventListener: () => {},
          isSecureContext: true,
          setTimeout: (fn, ms) => { timers.push({ fn: fn, at: now + ms }); },
        };
        vm.createContext(sandbox);
        vm.runInContext(fs.readFileSync(process.argv[2], 'utf8'), sandbox);
        const advance = (ms) => {
          for (const end = now + ms; ;) {
            timers.sort((a, b) => a.at - b.at);
            if (!timers.length || timers[0].at > end) { now = end; return; }
            const next = timers.shift();
            now = next.at;
            next.fn();
          }
        };
        sandbox.__stapelPwa.ready.then(() => {
          for (const step of process.argv.slice(3)) {
            if (step === 'apply') log.push('apply ' + sandbox.__stapelPwa.applyUpdate());
            else if (step === 'switch') changed.forEach((h) => h({}));
            else advance(Number(step));
          }
          console.log(log.join('\n'));
        });
    """.trimIndent()

    private fun run(vararg steps: String): List<String> {
        val dir = Files.createTempDirectory("stapel-pwa-apply").toFile()
        val subject = File(dir, "pwa.js").apply { writeText(PWA_SCRIPT) }
        val script = File(dir, "harness.js").apply { writeText(harness) }
        val process = ProcessBuilder(listOf("node", script.path, subject.path) + steps).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText().trim()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0, "the harness failed:\n$out")
        return out.lines()
    }

    @Test
    fun aSwitchRightAwayReloadsOnceAndOpensNoFrame() {
        assertEquals(listOf("STAPEL_SKIP_WAITING", "apply true", "reload@100"), run("apply", "100", "switch", "20000"))
    }

    @Test
    fun aHeldSwitchIsNudgedByAHiddenFrameAndThePageReloadsOnlyAfterIt() {
        assertEquals(
            listOf("STAPEL_SKIP_WAITING", "apply true", "iframe https://app.test/app/offline.html hidden@500", "remove", "iframe https://app.test/app/offline.html hidden@1000", "reload@1100", "remove"),
            run("apply", "1100", "switch", "20000"),
        )
    }

    @Test
    fun aSecondCallDoesNotStartASecondSwitch() {
        assertEquals(listOf("STAPEL_SKIP_WAITING", "apply true", "apply true", "reload@0"), run("apply", "apply", "switch", "20000"))
    }

    @Test
    fun aPageThatNeverSwitchesReloadsOnceAtTheEnd() {
        assertEquals(listOf("reload@10000"), run("apply", "60000").filter { it.startsWith("reload") })
    }
}
