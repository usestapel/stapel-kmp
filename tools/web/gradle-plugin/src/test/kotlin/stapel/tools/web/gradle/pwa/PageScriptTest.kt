package stapel.tools.web.gradle.pwa

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The page script's half of a notification tap, run in Node against a stand-in page (the worker's
 * messages, the controller it answers, `location.assign`, a clock for the hold): what reaches the app's
 * router, what the worker is told, and when the page navigates by itself.
 */
class PageScriptTest {
    private val harness = """
        const fs = require('fs');
        const vm = require('vm');
        const code = fs.readFileSync(process.argv[2], 'utf8');
        const scenario = JSON.parse(process.argv[3]);
        const log = [];
        let now = 0;
        let timers = [];
        const listeners = {};
        const worker = { postMessage: (m) => log.push('tell ' + m.type + (m.tap !== undefined ? ' ' + m.tap : '')) };
        const container = {
          controller: scenario.uncontrolled ? null : worker,
          addEventListener: (type, handler) => { (listeners[type] = listeners[type] || []).push(handler); },
          startMessages: () => {},
          register: () => new Promise(() => {}),
        };
        const sandbox = {
          URL: URL,
          navigator: { serviceWorker: container, userAgent: 'test' },
          location: { href: scenario.href || 'https://app.test/app/home', origin: 'https://app.test', assign: (u) => log.push('assign ' + u), reload: () => log.push('reload') },
          document: { currentScript: { src: 'https://app.test/app/pwa.js' } },
          addEventListener: () => {},
          matchMedia: () => ({ matches: false }),
          isSecureContext: true,
          setTimeout: (fn, ms) => { timers.push({ fn: fn, at: now + ms }); },
        };
        vm.createContext(sandbox);
        vm.runInContext(code, sandbox);
        const fire = (type, event) => (listeners[type] || []).forEach((h) => h(event));
        for (const step of scenario.steps) {
          if (step.do === 'open') {
            fire('message', { data: { type: 'stapel.push.open', url: step.url, tap: step.tap, data: step.data, title: 'T', body: 'B', here: step.here }, source: worker });
          } else if (step.do === 'router') {
            sandbox.__stapelPwa.onPushOpen((url, tap, data, title, body, here) => {
              log.push('route ' + url + (data.notification_id ? ' id=' + data.notification_id : '') + ' data.url=' + data.url + (here ? ' here' : ''));
              if (step.answer === 'throw') throw new Error('router failed');
              return step.answer;
            });
          } else if (step.do === 'advance') {
            now += step.ms;
            const due = timers.filter((t) => t.at <= now);
            timers = timers.filter((t) => t.at > now);
            due.forEach((t) => t.fn());
          } else if (step.do === 'controllerchange') {
            fire('controllerchange', {});
          }
        }
        console.log(JSON.stringify(log));
    """.trimIndent()

    private fun run(scenario: String): List<String> = runInNode(harness, PWA_SCRIPT, scenario)

    @Test
    fun thePageAsksForAMissedRouteOnStartAndWhenANewWorkerTakesControl() {
        assertEquals(
            listOf("tell stapel.push.ready", "tell stapel.push.ready"),
            run("""{"steps":[{"do":"controllerchange"}]}"""),
        )
        assertEquals(emptyList(), run("""{"uncontrolled":true,"steps":[]}"""), "an uncontrolled page has no worker to ask")
    }

    @Test
    fun theRouterIsToldWhenTheWindowIsAlreadyOnTheUrlByThePageItself() {
        // The window the tap opened (cold start): the worker's route says not here, the page is on the URL.
        val opened = run("""{"href":"https://app.test/app/news/7","steps":[{"do":"router","answer":true},{"do":"open","url":"/app/news/7","tap":"t1","here":false}]}""")
        assertTrue(opened.any { it.startsWith("route ") && it.endsWith(" here") }, "the window on the URL was not told: $opened")
        // Held while the app starts: here is decided when the route reaches the router.
        val held = run(
            """{"href":"https://app.test/app/news/7","steps":[{"do":"open","url":"/app/news/7","tap":"t1"},{"do":"router","answer":true},{"do":"open","url":"/app/news/7","tap":"t2"}]}""",
        )
        assertTrue(held.filter { it.startsWith("route ") }.all { it.endsWith(" here") }, "$held")
        // A worker that says here for a window elsewhere is not believed.
        val elsewhere = run("""{"steps":[{"do":"router","answer":true},{"do":"open","url":"/app/news/7","tap":"t1","here":true}]}""")
        assertTrue(elsewhere.any { it.startsWith("route ") && !it.endsWith(" here") }, "the worker's flag was trusted: $elsewhere")
    }

    @Test
    fun theAppsRouterTakesTheCheckedUrlAndTheTapIsAnsweredWithoutANavigation() {
        val log = run(
            """{"steps":[{"do":"router","answer":true},
               {"do":"open","url":"https://app.test/app/news/7","tap":"t1","data":{"url":"https://evil.example/","notification_id":"n-7"}}]}""",
        )
        assertEquals(
            listOf("tell stapel.push.ready", "route https://app.test/app/news/7 id=n-7 data.url=https://app.test/app/news/7", "tell stapel.push.opened t1"),
            log,
        )
    }

    @Test
    fun aRefusedOrFailingRouteFallsBackToANavigationAfterTheAnswer() {
        for (answer in listOf("false", "\"throw\"")) {
            val log = run("""{"steps":[{"do":"router","answer":$answer},{"do":"open","url":"/app/news/7","tap":"t1"}]}""")
            assertEquals(
                listOf("tell stapel.push.opened t1", "assign https://app.test/app/news/7"),
                log.drop(2),
                "answer=$answer: $log",
            )
        }
    }

    @Test
    fun aLinkToAnotherOriginOrOutsideTheScopeIsIgnored() {
        for (url in listOf("https://evil.example/app/x", "/admin/", "https://app.test/application")) {
            val log = run("""{"steps":[{"do":"router","answer":true},{"do":"open","url":"$url","tap":"t1"},{"do":"advance","ms":60000}]}""")
            assertEquals(listOf("tell stapel.push.ready"), log, url)
        }
    }

    @Test
    fun aTapDeliveredTwiceIsRoutedOnceAndAnsweredTwice() {
        val log = run(
            """{"steps":[{"do":"router","answer":true},{"do":"open","url":"/app/a","tap":"t1"},{"do":"open","url":"/app/a","tap":"t1"}]}""",
        )
        assertEquals(1, log.count { it.startsWith("route ") }, log.toString())
        assertEquals(2, log.count { it == "tell stapel.push.opened t1" }, log.toString())
    }

    @Test
    fun aRouteThatArrivesBeforeTheAppStartedIsHeldForItsRouter() {
        val log = run(
            """{"href":"https://app.test/app/news/7","steps":[{"do":"open","url":"/app/news/7","tap":"t1","data":{"notification_id":"n-7"}},
               {"do":"advance","ms":3000},{"do":"router","answer":true}]}""",
        )
        assertEquals(
            listOf("tell stapel.push.ready", "route https://app.test/app/news/7 id=n-7 data.url=https://app.test/app/news/7 here", "tell stapel.push.opened t1"),
            log,
            "a cold start lost the tap (the app never saw it, so the feed row stays unread)",
        )
    }

    @Test
    fun withoutARouterTheHeldRouteNavigatesAfterTheHoldUnlessThePageIsAlreadyThere() {
        val elsewhere = run("""{"steps":[{"do":"open","url":"/app/news/7","tap":"t1"},{"do":"advance","ms":${PUSH_ROUTE_HOLD_MS - 1}}]}""")
        assertEquals(listOf("tell stapel.push.ready"), elsewhere, "navigated before the app had its chance")
        val later = run("""{"steps":[{"do":"open","url":"/app/news/7","tap":"t1"},{"do":"advance","ms":$PUSH_ROUTE_HOLD_MS}]}""")
        assertEquals(listOf("tell stapel.push.ready", "tell stapel.push.opened t1", "assign https://app.test/app/news/7"), later)
        val there = run("""{"href":"https://app.test/app/news/7","steps":[{"do":"open","url":"/app/news/7","tap":"t1"},{"do":"advance","ms":$PUSH_ROUTE_HOLD_MS}]}""")
        assertEquals(listOf("tell stapel.push.ready", "tell stapel.push.opened t1"), there, "reloaded the page it is already on")
    }
}
