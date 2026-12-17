package stapel.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.HtmlElementView
import androidx.compose.ui.window.ComposeViewport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@JsFun(
    """(id) => {
    const d = document.createElement('div');
    d.id = id;
    d.style.position = 'fixed'; d.style.left = '0px'; d.style.top = '0px'; d.style.width = '400px'; d.style.height = '700px';
    document.body.appendChild(d);
    return d;
}""",
)
private external fun host(id: String): Element

@JsFun("(id) => document.getElementById(id).remove()")
private external fun removeHost(id: String)

@JsFun("() => { const d = document.createElement('div'); d.id = 'stapel-probe'; d.style.width = '100%'; d.style.height = '100%'; return d; }")
private external fun probe(): HTMLElement

@JsFun("(x, y) => { const e = document.elementFromPoint(x, y); return e ? (e.id || e.tagName) : 'none'; }")
private external fun topIdAt(x: Int, y: Int): String

@JsFun("(id) => { const v = document.getElementById(id).querySelector('video'); return v ? (v.videoWidth > 0 && !v.paused) : false; }")
private external fun videoPlaying(hostId: String): Boolean

// Holds the tracks of the screen's <video> (the session clears srcObject when it stops, the element leaves the page).
@JsFun("(id) => { const v = document.getElementById(id).querySelector('video'); globalThis.__embedTracks = v && v.srcObject ? v.srcObject.getTracks() : []; return globalThis.__embedTracks.length; }")
private external fun holdTracks(hostId: String): Int

@JsFun("() => globalThis.__embedTracks.map((t) => t.readyState).join(',')")
private external fun heldTrackStates(): String

@JsFun("(id) => { const v = document.getElementById(id).querySelector('video'); if (!v) return ''; const r = v.getBoundingClientRect(); return [Math.round(r.top), Math.round(r.bottom), Math.round(r.left), Math.round(r.right)].join(','); }")
private external fun videoRect(hostId: String): String

/**
 * Where Compose for web puts an HTML element relative to its canvas — the fact the screen's layout is
 * built on: the element sits ABOVE the canvas (the interop container follows the canvas in the DOM), so
 * nothing Compose draws can cover it and pointer input over it goes to the element. The capture screen
 * therefore lays the `<video>` in its own region between the Compose bars and hides it while anything
 * must cover it.
 */
class EmbeddingTest {
    private suspend fun until(ms: Long = 15_000, ok: () -> Boolean): Boolean = withContext(Dispatchers.Default) {
        var waited = 0L
        while (!ok() && waited < ms) {
            delay(50)
            waited += 50
        }
        ok()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun anHtmlElementSitsAboveEverythingComposeDraws() = runTest(timeout = 60.seconds) {
        ComposeViewport(host("embed-host")) {
            Box(Modifier.fillMaxSize()) {
                HtmlElementView(factory = { probe() }, modifier = Modifier.size(200.dp))
                // Drawn after the element, over the same pixels: in Compose terms it is on top.
                Box(Modifier.size(100.dp).background(Color.Red))
            }
        }
        assertTrue(until { topIdAt(50, 50) != "none" && topIdAt(50, 50) != "embed-host" })
        assertEquals("stapel-probe", topIdAt(50, 50), "the HTML element is the topmost node where a Compose box covers it")
        removeHost("embed-host")
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun theCaptureScreenPlaysTheVideoBetweenItsBarsAndStopsOnCancel() = runTest(timeout = 60.seconds) {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val session = CaptureSession(BrowserCameraPort, PhotoRequest(explain = false), scope)
        ComposeViewport(host("screen-host")) {
            StapelTheme(skin = FoundationSkin) { CameraCaptureScreen(session) }
        }
        session.start()
        assertTrue(until { videoPlaying("screen-host") }, "a playing <video> in the screen: ${session.state.value}")
        val (top, bottom) = videoRect("screen-host").split(',').map { it.toInt() }
        assertTrue(top >= 56, "the video starts below the 56 dp top bar: top=$top")
        assertTrue(bottom <= 700 - 76, "the video ends above the shutter bar: bottom=$bottom")
        assertEquals(1, holdTracks("screen-host"), "one video track, no audio")
        session.cancel()
        assertEquals("ended", heldTrackStates(), "cancel stops the camera's track itself, not just the element")
        assertTrue(until { !videoPlaying("screen-host") })
        scope.cancel()
        removeHost("screen-host")
    }
}
