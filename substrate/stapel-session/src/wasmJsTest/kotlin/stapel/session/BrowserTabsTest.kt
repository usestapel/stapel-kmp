package stapel.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** Another document of this origin writes: that is what another tab is to `localStorage`. */
@JsFun(
    """(key, value) => {
        const f = document.createElement('iframe');
        document.body.appendChild(f);
        f.contentWindow.localStorage.setItem(key, value);
        f.remove();
    }""",
)
private external fun writeFromAnotherDocument(key: String, value: String)

@JsFun("() => localStorage.clear()")
private external fun clearStorage()

class BrowserTabsTest {
    @AfterTest
    fun clean() = clearStorage()

    @Test
    fun aWriteOfAnotherDocumentIsHeardAndRead() = runTest {
        val tabs = platformOtherTabs("test.tabs.ns")!!
        withContext(Dispatchers.Default) {
            val heard = CompletableDeferred<Unit>()
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                tabs.changes.first()
                heard.complete(Unit)
            }
            writeFromAnotherDocument("test.tabs.ns.tabs", "hello")
            withTimeout(5.seconds) { heard.await() }
            job.cancel()
        }
        assertEquals("hello", tabs.read())
        tabs.write("back")
        assertEquals("back", platformOtherTabs("test.tabs.ns")!!.read())
    }
}
