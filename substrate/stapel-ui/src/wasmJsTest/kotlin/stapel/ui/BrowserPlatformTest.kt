@file:OptIn(ExperimentalTestApi::class)

package stapel.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// `window.matchMedia` replaced by lists the test controls: `__media.set(query, matches)` changes one and
// fires its `change` event, as the browser does when the OS setting or the pointer changes.

@JsFun(
    """() => {
    const lists = {};
    const original = window.matchMedia;
    window.matchMedia = (q) => {
        if (!lists[q]) {
            const listeners = new Set();
            lists[q] = { matches: false, media: q,
                addEventListener: (t, h) => listeners.add(h), removeEventListener: (t, h) => listeners.delete(h),
                listeners };
        }
        return lists[q];
    };
    globalThis.__media = {
        set: (q, v) => { window.matchMedia(q); lists[q].matches = v; lists[q].listeners.forEach((h) => h({ matches: v })); },
        listeners: (q) => (lists[q] ? lists[q].listeners.size : 0),
        restore: () => { window.matchMedia = original; },
    };
}""",
)
private external fun fakeMatchMedia()

@JsFun("(q, v) => globalThis.__media.set(q, v)")
private external fun setMedia(query: String, matches: Boolean)

@JsFun("(q) => globalThis.__media.listeners(q)")
private external fun listeners(query: String): Int

@JsFun("() => { if (globalThis.__media) globalThis.__media.restore(); }")
private external fun restoreMatchMedia()

@JsFun("() => document.documentElement.style.colorScheme")
private external fun colorScheme(): String

class BrowserPlatformTest {
    @AfterTest
    fun restore() = restoreMatchMedia()

    @Test
    fun reduceMotionFollowsTheMediaQueryWhileComposed() = runComposeUiTest {
        fakeMatchMedia()
        var seen = false
        val show = mutableStateOf(true)
        setContent { if (show.value) seen = platformReduceMotion() }
        waitForIdle()
        assertEquals(false, seen)
        setMedia(REDUCED_MOTION, true)
        waitForIdle()
        assertEquals(true, seen, "a change event recomposes, the value is not read once")
        setMedia(REDUCED_MOTION, false)
        waitForIdle()
        assertEquals(false, seen)
        assertEquals(1, listeners(REDUCED_MOTION))
        show.value = false
        waitForIdle()
        assertEquals(0, listeners(REDUCED_MOTION), "the listener goes with the composition")
    }

    @Test
    fun theInputKindFollowsThePrimaryPointer() = runComposeUiTest {
        fakeMatchMedia()
        var input: StapelInput? = null
        setContent { input = observedPlatformInput() }
        waitForIdle()
        assertEquals(StapelInput.Pointer, input)
        assertEquals(StapelInput.Pointer, platformInput)
        setMedia(COARSE_POINTER, true)
        waitForIdle()
        assertEquals(StapelInput.Touch, input)
        assertEquals(StapelInput.Touch, platformInput)
    }

    @Test
    fun theOutermostThemeSetsTheDocumentColorScheme() = runComposeUiTest {
        val dark = mutableStateOf(true)
        setContent { StapelSystemBarsProbe(dark = dark.value) }
        waitForIdle()
        assertEquals("dark", colorScheme())
        dark.value = false
        waitForIdle()
        assertEquals("light", colorScheme())
    }
}

@androidx.compose.runtime.Composable
private fun StapelSystemBarsProbe(dark: Boolean) {
    RootSystemBars(SystemBarRequests(), themeDark = dark)
}
