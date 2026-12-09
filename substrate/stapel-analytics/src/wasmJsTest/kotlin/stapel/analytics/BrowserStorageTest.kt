package stapel.analytics

import kotlinx.coroutines.test.runTest
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@JsFun("(k) => localStorage.getItem(k)")
private external fun rawRead(key: String): String?

@JsFun("() => localStorage.clear()")
private external fun clearStorage()

class BrowserStorageTest {
    @AfterTest
    fun clean() = clearStorage()

    @Test
    fun valuesLiveInLocalStorageUnderTheNamespace() = runTest {
        val storage = platformAnalyticsStorage(PlatformContext(), defaultDispatchers(), "test-analytics")
        assertNull(storage.read("queue"))
        storage.write("queue", "[1,2]")
        assertEquals("[1,2]", rawRead("test-analytics.queue"))
        assertEquals("[1,2]", platformAnalyticsStorage(PlatformContext(), defaultDispatchers(), "test-analytics").read("queue"))
        storage.write("queue", null)
        assertNull(rawRead("test-analytics.queue"))
        assertNull(storage.read("queue"))
    }

    @Test
    fun keysAreLowerCaseWords() = runTest {
        assertFailsWith<IllegalArgumentException> {
            platformAnalyticsStorage(PlatformContext(), defaultDispatchers()).write("../x", "v")
        }
    }
}
