package stapel.tools.web.gradle.pwa

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * The generated worker's push and click handlers, run in Node against a stand-in `self` (clients,
 * registration, windows that answer or not). Node comes from `NODE_BIN`, the `PATH`, or the toolchain the
 * Kotlin plugin downloads; without one the test fails naming the fix.
 */
class ServiceWorkerTest {
    private val node: String by lazy {
        System.getenv("NODE_BIN")?.takeIf { File(it).canExecute() }
            ?: System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, "node") }.firstOrNull { it.canExecute() }?.path
            ?: File(System.getProperty("user.home"), ".gradle/nodejs").listFiles().orEmpty()
                .map { File(it, "bin/node") }.firstOrNull { it.canExecute() }?.path
            ?: fail("no Node.js: set NODE_BIN, put node on the PATH, or run a wasmJs build once (it downloads one)")
    }

    private val harness = """
        const fs = require('fs');
        const code = fs.readFileSync(process.argv[2], 'utf8');
        const scenario = JSON.parse(process.argv[3]);
        const log = [];
        const handlers = {};
        const client = (c) => ({
          url: c.url, focused: !!c.focused, visibilityState: c.visible ? 'visible' : 'hidden',
          focus: async function () { log.push('focus ' + c.url); return this; },
          navigate: async (u) => { log.push('navigate ' + u); return {}; },
          postMessage: (m, ports) => {
            log.push('post ' + m.type + (m.url ? ' ' + m.url : '') + (m.data && m.data.url ? ' data.url=' + m.data.url : ''));
            if (c.answers && ports && ports[0]) ports[0].postMessage({ handled: true });
          },
        });
        const self = {
          addEventListener: (type, handler) => { handlers[type] = handler; },
          location: { origin: 'https://app.test' },
          registration: { scope: 'https://app.test/app/', showNotification: async (title, options) => { log.push('show ' + title + ' url=' + options.data.url); } },
          clients: {
            matchAll: async () => (scenario.windows || []).map(client),
            openWindow: async (url) => { log.push('open ' + url); return null; },
            claim: async () => {},
          },
          skipWaiting: () => {},
        };
        new Function('self', 'caches', code)(self, {});
        let pending = null;
        const event = {
          waitUntil: (p) => { pending = p; },
          data: scenario.payload ? { json: () => scenario.payload, text: () => '' } : null,
          notification: { close: () => {}, title: 'T', body: 'B', data: scenario.data || {} },
        };
        handlers[scenario.event](event);
        Promise.resolve(pending).then(() => { console.log(JSON.stringify(log)); process.exit(0); },
          (e) => { console.log(JSON.stringify(log.concat(['error ' + e]))); process.exit(0); });
    """.trimIndent()

    private fun run(scenario: String): List<String> {
        val dir = Files.createTempDirectory("stapel-sw").toFile()
        val sw = File(dir, "sw.js").apply { writeText(serviceWorker("0123456789abcdef", listOf("index.html"))) }
        val script = File(dir, "harness.js").apply { writeText(harness) }
        val process = ProcessBuilder(node, script.path, sw.path, scenario).redirectErrorStream(true).start()
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail("the worker harness did not finish")
        }
        val out = process.inputStream.bufferedReader().readText().trim()
        return Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(out.lines().last()).map { it.groupValues[1].replace("\\\"", "\"") }.toList()
    }

    @Test
    fun aTapIsRoutedInTheOpenAppWithoutAReload() {
        val log = run(
            """{"event":"notificationclick","data":{"url":"/app/news/7"},"windows":[{"url":"https://app.test/app/home","visible":true,"answers":true}]}""",
        )
        assertEquals(
            listOf("focus https://app.test/app/home", "post stapel-push-open https://app.test/app/news/7 data.url=/app/news/7"),
            log,
            "the open app was not asked to route (or a window was opened beside it)",
        )
    }

    @Test
    fun anAppWindowThatDoesNotAnswerIsNavigated() {
        val log = run("""{"event":"notificationclick","data":{"url":"/app/news/7"},"windows":[{"url":"https://app.test/app/home"}]}""")
        assertEquals("navigate https://app.test/app/news/7", log.last())
        assertEquals(0, log.count { it.startsWith("open ") })
    }

    @Test
    fun withoutAnAppWindowANewOneOpensOnTheLink() {
        val log = run(
            """{"event":"notificationclick","data":{"url":"/app/news/7"},"windows":[{"url":"https://app.test/other/","answers":true}]}""",
        )
        assertEquals(listOf("open https://app.test/app/news/7"), log, "a window outside the app's scope was used, or nothing opened")
    }

    @Test
    fun aLinkToAnotherOriginOpensTheStartPage() {
        val log = run("""{"event":"notificationclick","data":{"url":"https://evil.example/phish"},"windows":[]}""")
        assertEquals(listOf("open https://app.test/app/"), log)
    }

    @Test
    fun anFcmPushIsShownAndItsLinkStandsInForAMissingUrl() {
        val log = run(
            """{"event":"push","payload":{"notification":{"title":"News"},"data":{"group":"system"},"fcmOptions":{"link":"https://app.test/app/news/9"},"fcmMessageId":"m-9"},"windows":[{"url":"https://app.test/app/home"}]}""",
        )
        assertEquals(listOf("show News url=https://app.test/app/news/9", "post stapel-push data.url=https://app.test/app/news/9"), log)
    }
}
