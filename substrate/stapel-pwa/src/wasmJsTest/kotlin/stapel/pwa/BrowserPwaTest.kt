package stapel.pwa

import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A stand-in for the generated page script: the same `globalThis.__stapelPwa` shape, driven by the test. */
@JsFun(
    """(install, update) => {
        const listeners = [];
        const stub = {
            state: { install: install, update: update },
            subscribe: (l) => { listeners.push(l); return () => {}; },
            emit: () => listeners.forEach((l) => l()),
            installAnswer: 'accepted',
            install: () => { const a = stub.installAnswer; stub.state.install = a === 'accepted' ? 'installed' : 'unsupported'; stub.emit(); return Promise.resolve(a); },
            applied: 0,
            applyUpdate: () => { if (stub.state.update !== 'waiting') return false; stub.applied++; return true; },
            checkForUpdate: () => Promise.resolve(true),
            ready: Promise.resolve(null),
        };
        globalThis.__stapelPwa = stub;
    }""",
)
private external fun installStub(install: String, update: String)

@JsFun("(install, update) => { const s = globalThis.__stapelPwa; s.state.install = install; s.state.update = update; s.emit(); }")
private external fun change(install: String, update: String)

@JsFun("(answer) => { globalThis.__stapelPwa.installAnswer = answer; }")
private external fun answerInstallWith(answer: String)

@JsFun("() => globalThis.__stapelPwa.applied")
private external fun applied(): Int

@JsFun("() => { delete globalThis.__stapelPwa; }")
private external fun removeStub()

class BrowserPwaTest {
    @AfterTest
    fun cleanUp() = removeStub()

    @Test
    fun thePageScriptsStatesAreReadAndFollowed() {
        installStub("unsupported", "current")
        val pwa = BrowserPwa()
        assertEquals(PwaInstall.Unsupported, pwa.install.value)
        change("prompt", "current")
        assertEquals(PwaInstall.Prompt, pwa.install.value, "beforeinstallprompt arrived")
        change("ios", "waiting")
        assertEquals(PwaInstall.IosManual, pwa.install.value)
        assertEquals(PwaUpdate.Waiting, pwa.update.value)
        change("installed", "current")
        assertEquals(PwaInstall.Installed, pwa.install.value)
    }

    @Test
    fun theInstallDialogsAnswerIsData() = runTest {
        installStub("prompt", "current")
        val pwa = BrowserPwa()
        assertEquals(InstallOutcome.Accepted, pwa.requestInstall())
        assertEquals(PwaInstall.Installed, pwa.install.value)
        change("prompt", "current")
        answerInstallWith("dismissed")
        assertEquals(InstallOutcome.Dismissed, pwa.requestInstall())
        answerInstallWith("unavailable")
        assertEquals(InstallOutcome.Unavailable, pwa.requestInstall())
    }

    @Test
    fun onlyAWaitingBuildIsApplied() {
        installStub("unsupported", "current")
        val pwa = BrowserPwa()
        assertFalse(pwa.applyUpdate())
        change("unsupported", "waiting")
        assertTrue(pwa.applyUpdate())
        assertEquals(1, applied())
    }

    @Test
    fun withoutAWorkerPushIsUnsupported() = runTest {
        installStub("unsupported", "current")
        val pwa = BrowserPwa()
        assertIs<PushSubscribeResult.Unsupported>(pwa.subscribePush("BEl62iUYgUivxIkv69yViEuiBIa-Ib9-SkvMeAtA3LFgDzkrxZJjSgSnfckjBJuBkr3qBUYIHBQFLXYp5Nksh8U"))
        assertNull(pwa.currentPushSubscription())
        assertTrue(pwa.unsubscribePush())
    }

    @Test
    fun aSubscriptionIsReadFromItsJson() {
        val json = """{"endpoint":"https://push.example.test/send/abc","expirationTime":null,"keys":{"p256dh":"BPk","auth":"q1w"}}"""
        val subscription = assertNotNull(subscriptionOf(json))
        assertEquals("https://push.example.test/send/abc", subscription.endpoint)
        assertEquals("BPk", subscription.p256dh)
        assertEquals("q1w", subscription.auth)
        assertNull(subscriptionOf("""{"endpoint":"x"}"""), "no keys: not a usable subscription")
    }

    @Test
    fun withoutThePageScriptItIsNotAWebApp() {
        removeStub()
        assertEquals(PwaInstall.Unsupported, StapelPwa.None.install.value)
    }
}
