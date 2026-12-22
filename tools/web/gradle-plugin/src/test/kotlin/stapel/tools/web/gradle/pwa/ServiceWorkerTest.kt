package stapel.tools.web.gradle.pwa

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Node.js for the generated scripts' tests: `NODE_BIN`, the `PATH`, or the toolchain the Kotlin plugin downloads. */
internal val node: String by lazy {
    System.getenv("NODE_BIN")?.takeIf { File(it).canExecute() }
        ?: System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, "node") }.firstOrNull { it.canExecute() }?.path
        ?: File(System.getProperty("user.home"), ".gradle/nodejs").listFiles().orEmpty()
            .map { File(it, "bin/node") }.firstOrNull { it.canExecute() }?.path
        ?: fail("no Node.js: set NODE_BIN, put node on the PATH, or run a wasmJs build once (it downloads one)")
}

/** Runs [harness] in Node on [code] (written to a file) with the [scenario] JSON; the last line of its output, as strings. */
internal fun runInNode(harness: String, code: String, scenario: String): List<String> {
    val dir = Files.createTempDirectory("stapel-pwa-js").toFile()
    val subject = File(dir, "subject.js").apply { writeText(code) }
    val script = File(dir, "harness.js").apply { writeText(harness) }
    val process = ProcessBuilder(node, script.path, subject.path, scenario).redirectErrorStream(true).start()
    if (!process.waitFor(30, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        fail("the harness did not finish")
    }
    val out = process.inputStream.bufferedReader().readText().trim()
    val last = out.lines().last()
    if (!last.startsWith("[")) fail("the harness failed:\n$out")
    return Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(last).map { it.groupValues[1].replace("\\\"", "\"") }.toList()
}

/**
 * The generated worker's push, tap and route-keeping handlers, run in Node against a stand-in `self` that
 * keeps the browser's rules: one tap has ONE window interaction (Chromium's `focus()` and `openWindow()`
 * draw from the same allowance, and `navigate()` of a window needs it too; a second use is refused and
 * journalled as `refused …`), `navigate()` rejects for a window the worker does not control, Cache Storage
 * outlives a stopped worker (`restart`), and time is the scenario's (`advance`).
 */
class ServiceWorkerTest {
    private val harness = """
        const fs = require('fs');
        const code = fs.readFileSync(process.argv[2], 'utf8');
        const scenario = JSON.parse(process.argv[3]);
        const log = [];
        let now = 1000000;
        Date.now = () => now;
        let allowance = 0;
        const spend = (what) => { if (allowance <= 0) { log.push('refused ' + what); return false; } allowance--; return true; };
        const windows = (scenario.windows || []).map((w) => Object.assign({ controlled: true }, w));
        const stored = new Map();
        const cacheStorage = scenario.noCaches ? undefined : {
          open: async (name) => ({
            match: async (key) => stored.has(name + '|' + key) ? { json: async () => JSON.parse(stored.get(name + '|' + key)) } : undefined,
            put: async (key, response) => { stored.set(name + '|' + key, await response.text()); },
            addAll: async () => {},
          }),
          keys: async () => [], delete: async () => true,
        };
        const client = (w) => ({
          id: w.id, url: w.url, focused: !!w.focused,
          focus: async function () {
            if (!spend('focus ' + w.url)) throw new Error('InvalidAccessError: not allowed to focus');
            log.push('focus ' + w.url); return this;
          },
          navigate: async (u) => {
            if (!w.controlled) { log.push('refused navigate (not controlled) ' + w.url); throw new TypeError('not controlled'); }
            if (!spend('navigate ' + u)) throw new Error('not allowed');
            log.push('navigate ' + u); return {};
          },
          postMessage: (m) => {
            if (m.type === 'stapel.push.open') {
              log.push('post ' + w.id + ' open ' + m.url + (m.data && m.data.notification_id ? ' id=' + m.data.notification_id : '') + (m.here ? ' here' : ''));
              lastTap = m.tap;
            } else if (m.type === 'stapel.push') {
              log.push('post ' + w.id + ' push ' + m.push.url + ' displayed=' + m.push.displayed);
            } else log.push('post ' + w.id + ' ' + m.type);
          },
        });
        let lastTap = null;
        const self = {
          addEventListener: (type, handler) => { handlers[type] = handler; },
          location: { origin: 'https://app.test' },
          registration: { scope: 'https://app.test/app/', showNotification: async (title, options) => { log.push('show ' + title + ' url=' + options.data.url); } },
          clients: {
            matchAll: async (o) => windows.filter((w) => (o && o.includeUncontrolled) || w.controlled).map(client),
            openWindow: async (url) => { if (!spend('open ' + url)) throw new TypeError('Not allowed to open a window'); log.push('open ' + url); return null; },
            get: async (id) => { const w = windows.find((x) => x.id === id); return w ? client(w) : undefined; },
            claim: async () => {},
          },
          skipWaiting: () => {},
        };
        let handlers = {};
        const start = () => { handlers = {}; new Function('self', 'caches', code)(self, cacheStorage); };
        start();
        const settle = async (event) => { if (event.pending) await Promise.resolve(event.pending).catch((e) => log.push('error ' + e)); };
        (async () => {
          for (const step of scenario.steps) {
            const event = { waitUntil: (p) => { event.pending = p; } };
            if (step.do === 'click') {
              allowance = 1;
              event.notification = { close: () => {}, title: 'T', body: 'B', data: step.data || {} };
              handlers.notificationclick(event);
              await settle(event);
              allowance = 0;
            } else if (step.do === 'push') {
              event.data = { json: () => step.payload, text: () => '' };
              handlers.push(event);
              await settle(event);
            } else if (step.do === 'ready' || step.do === 'opened') {
              const w = windows.find((x) => x.id === step.from);
              event.data = step.do === 'ready' ? { type: 'stapel.push.ready' } : { type: 'stapel.push.opened', tap: lastTap };
              event.source = w ? client(w) : null;
              handlers.message(event);
              await settle(event);
            } else if (step.do === 'advance') {
              now += step.ms;
            } else if (step.do === 'restart') {
              start();
            } else if (step.do === 'activate') {
              handlers.activate(event);
              await settle(event);
            } else if (step.do === 'window') {
              windows.push(Object.assign({ controlled: true }, step.window));
            } else if (step.do === 'dump') {
              log.push('stored ' + [...stored.values()].join(' '));
            } else if (step.do === 'close') {
              windows.splice(windows.findIndex((x) => x.id === step.id), 1);
            }
          }
          console.log(JSON.stringify(log));
          process.exit(0);
        })().catch((e) => { console.log(JSON.stringify(log.concat(['crash ' + e]))); process.exit(0); });
    """.trimIndent()

    private fun run(scenario: String): List<String> =
        runInNode(harness, serviceWorker("0123456789abcdef", listOf("index.html")), scenario).also { log ->
            assertTrue(log.none { it.startsWith("refused") || it.startsWith("crash") || it.startsWith("error") }, "the tap broke a browser rule: $log")
        }

    private fun allowanceUses(log: List<String>) = log.count { it.startsWith("focus ") || it.startsWith("open ") || it.startsWith("navigate ") }

    @Test
    fun aTapFocusesTheOpenAppOnceAndPostsTheRouteNeverOpeningASecondWindow() {
        val log = run(
            """{"windows":[{"id":"w1","url":"https://app.test/app/home","focused":true}],
               "steps":[{"do":"click","data":{"url":"/app/news/7","notification_id":"n-7"}}]}""",
        )
        assertEquals(listOf("focus https://app.test/app/home", "post w1 open https://app.test/app/news/7 id=n-7"), log)
        assertEquals(1, allowanceUses(log))
    }

    @Test
    fun aWindowAlreadyOnTheLinkIsTheOneFocused() {
        val log = run(
            """{"windows":[{"id":"w1","url":"https://app.test/app/home","focused":true},{"id":"w2","url":"https://app.test/app/news/7"}],
               "steps":[{"do":"click","data":{"url":"/app/news/7"}}]}""",
        )
        assertEquals(listOf("focus https://app.test/app/news/7", "post w2 open https://app.test/app/news/7 here"), log, "the window on the link is told it is there")
    }

    @Test
    fun aSecondTapOnTheSameWindowReplacesItsRoute() {
        val log = run(
            """{"windows":[{"id":"w1","url":"https://app.test/app/home","focused":true}],
               "steps":[{"do":"click","data":{"url":"/app/a"}},{"do":"click","data":{"url":"/app/b"}},
                        {"do":"ready","from":"w1"},{"do":"ready","from":"w1"}]}""",
        )
        assertEquals(
            listOf(
                "focus https://app.test/app/home", "post w1 open https://app.test/app/a",
                "focus https://app.test/app/home", "post w1 open https://app.test/app/b",
                "post w1 open https://app.test/app/b",
            ),
            log,
            "the newest tap's route, once",
        )
    }

    @Test
    fun aRouteAtRestHoldsNoNotificationContentAndAWindowOutsideTheScopeGetsNone() {
        val log = run(
            """{"windows":[{"id":"o1","url":"https://app.test/other/","controlled":false}],
               "steps":[{"do":"click","data":{"url":"/app/a","notification_id":"n-1","secret":"s3cr3t"}},{"do":"dump"},
                        {"do":"ready","from":"o1"}]}""",
        )
        val stored = log.single { it.startsWith("stored ") }
        assertTrue("n-1" in stored && "s3cr3t" !in stored && "\"T\"" !in stored && "\"B\"" !in stored, "content at rest: $stored")
        assertTrue(log.none { it.startsWith("post o1") }, "a window outside the scope got a route: $log")
    }

    @Test
    fun anUncontrolledWindowIsNeverFocusedAndNavigatedANewOneOpensInstead() {
        val log = run(
            """{"windows":[{"id":"w1","url":"https://app.test/app/home","controlled":false}],
               "steps":[{"do":"click","data":{"url":"/app/news/7"}}]}""",
        )
        assertEquals(listOf("open https://app.test/app/news/7"), log)
    }

    @Test
    fun withoutAnAppWindowANewOneOpensOnTheLinkAndGetsItsRouteWhenItsPageStarts() {
        val log = run(
            """{"windows":[{"id":"x","url":"https://app.test/other/","controlled":false}],
               "steps":[{"do":"click","data":{"url":"/app/news/7","notification_id":"n-7"}},
                        {"do":"window","window":{"id":"w9","url":"https://app.test/app/news/7"}},
                        {"do":"ready","from":"w9"},{"do":"ready","from":"w9"}]}""",
        )
        assertEquals(listOf("open https://app.test/app/news/7", "post w9 open https://app.test/app/news/7 id=n-7"), log, "the cold start lost its route (or got it twice)")
    }

    @Test
    fun aLinkToAnotherOriginOrOutsideTheScopeOpensTheStartPage() {
        for (link in listOf("https://evil.example/phish", "/admin/", "javascript:alert(1)")) {
            assertEquals(listOf("open https://app.test/app/"), run("""{"steps":[{"do":"click","data":{"url":"$link"}}]}"""), link)
        }
    }

    @Test
    fun aRouteTheWindowCouldNotHearIsDeliveredOnItsReadyOnceAndForgottenOnOpened() {
        val log = run(
            """{"windows":[{"id":"w1","url":"https://app.test/app/home","focused":true}],
               "steps":[{"do":"click","data":{"url":"/app/a"}},{"do":"ready","from":"w1"},{"do":"ready","from":"w1"},
                        {"do":"click","data":{"url":"/app/b"}},{"do":"opened","from":"w1"},{"do":"ready","from":"w1"}]}""",
        )
        assertEquals(
            listOf(
                "focus https://app.test/app/home", "post w1 open https://app.test/app/a",
                "post w1 open https://app.test/app/a",
                "focus https://app.test/app/home", "post w1 open https://app.test/app/b",
            ),
            log,
        )
    }

    @Test
    fun aRouteSurvivesAStoppedWorkerAndExpiresAfterThirtySeconds() {
        val kept = run(
            """{"windows":[{"id":"w1","url":"https://app.test/app/home"}],
               "steps":[{"do":"click","data":{"url":"/app/a"}},{"do":"restart"},{"do":"advance","ms":29000},{"do":"ready","from":"w1"}]}""",
        )
        assertEquals("post w1 open https://app.test/app/a", kept.last(), "the route did not survive the worker being stopped")
        val expired = run(
            """{"windows":[{"id":"w1","url":"https://app.test/app/home"}],
               "steps":[{"do":"click","data":{"url":"/app/a"}},{"do":"advance","ms":30000},{"do":"ready","from":"w1"}]}""",
        )
        assertEquals(listOf("focus https://app.test/app/home", "post w1 open https://app.test/app/a"), expired)
        val memory = run(
            """{"noCaches":true,"windows":[{"id":"w1","url":"https://app.test/app/home"}],
               "steps":[{"do":"click","data":{"url":"/app/a"}},{"do":"ready","from":"w1"}]}""",
        )
        assertEquals("post w1 open https://app.test/app/a", memory.last(), "no Cache Storage: kept in memory")
    }

    @Test
    fun aNewWorkerDropsExpiredRoutesFromStorageWhenItActivates() {
        val log = run(
            """{"steps":[{"do":"click","data":{"url":"/app/a"}},{"do":"advance","ms":10000},{"do":"click","data":{"url":"/app/b"}},
               {"do":"advance","ms":25000},{"do":"restart"},{"do":"activate"},{"do":"dump"}]}""",
        )
        val stored = log.last()
        assertTrue(stored.startsWith("stored ") && "app/b" in stored, "the live route went: $log")
        assertTrue("app/a" !in stored, "an expired route outlived the activation: $stored")
    }

    @Test
    fun aWindowWithANewIdGetsTheNewestRouteOnlyWhenTheWindowItWasMeantForIsGone() {
        val meantStillThere = run(
            """{"windows":[{"id":"w1","url":"https://app.test/app/home"},{"id":"w2","url":"https://app.test/app/x"}],
               "steps":[{"do":"click","data":{"url":"/app/a"}},{"do":"ready","from":"w2"}]}""",
        )
        assertEquals(listOf("focus https://app.test/app/home", "post w1 open https://app.test/app/a"), meantStillThere)
        val navigatedAway = run(
            """{"windows":[{"id":"w1","url":"https://app.test/app/home"}],
               "steps":[{"do":"click","data":{"url":"/app/a"}},{"do":"close","id":"w1"},
                        {"do":"window","window":{"id":"w1b","url":"https://app.test/app/a"}},{"do":"ready","from":"w1b"}]}""",
        )
        assertEquals("post w1b open https://app.test/app/a", navigatedAway.last())
    }

    @Test
    fun atMostEightRoutesAreKept() {
        val windows = (1..9).joinToString(",") { """{"id":"w$it","url":"https://app.test/app/$it"}""" }
        val clicks = (1..9).joinToString(",") { """{"do":"click","data":{"url":"/app/$it"}}""" }
        val log = run("""{"windows":[$windows],"steps":[$clicks,{"do":"ready","from":"w1"},{"do":"ready","from":"w2"}]}""")
        assertEquals(19, log.size, "the oldest of nine routes (w1's) was kept: $log")
        assertEquals("post w2 open https://app.test/app/2 here", log.last())
    }

    @Test
    fun anFcmPushIsShownAndPostedWithItsLinkStandingInForAMissingUrl() {
        val log = run(
            """{"windows":[{"id":"w1","url":"https://app.test/app/home"}],
               "steps":[{"do":"push","payload":{"notification":{"title":"News"},"data":{"group":"system"},"fcmOptions":{"link":"https://app.test/app/news/9"},"fcmMessageId":"m-9"}}]}""",
        )
        assertEquals(listOf("show News url=https://app.test/app/news/9", "post w1 push https://app.test/app/news/9 displayed=true"), log)
    }

    @Test
    fun theConsolesClickActionIsTheLastStandIn() {
        val log = run("""{"steps":[{"do":"push","payload":{"notification":{"title":"N","click_action":"/app/c"}}}]}""")
        assertEquals(listOf("show N url=/app/c"), log)
    }
}
