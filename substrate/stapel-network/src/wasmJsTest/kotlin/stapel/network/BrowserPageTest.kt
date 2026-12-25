@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.network

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import stapel.config.Posture
import stapel.runtime.NoopLogger
import stapel.testing.testEnvironment
import stapel.testing.virtualTimeClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Which services are on the origin of the page the tests run in (Karma's, `http://localhost:<port>`). */
class BrowserPageTest {
    private val port = locationPort().toInt()

    /** What becomes of a service at [endpoint] that says it checks the account; [page] null is the real page. */
    private suspend fun TestScope.stateAt(endpoint: String, page: String? = null): ExpectedAccountState? {
        val environment = testEnvironment("$endpoint/", Posture.Prototype)
        val support = ExpectedAccountSupport { _, _ -> true }
        val services = if (page == null) {
            ExpectedAccountServices(ExpectedAccount(), environment, support, backgroundScope, virtualTimeClock())
        } else {
            ExpectedAccountServices(ExpectedAccount(), environment, support, backgroundScope, virtualTimeClock(), NoopLogger, page)
        }
        val told = services.tells("chat", wait = ExpectedAccountServices.COOKIE_WAIT)
        return services.states.value["chat"].also { assertEquals(it == ExpectedAccountState.Active, told, "$endpoint from $page") }
    }

    @Test
    fun aServiceOnThePagesOriginIsItsOwn() = runTest {
        assertTrue(port > 0)
        assertEquals("http://localhost:$port", browserPageOrigin())
        assertEquals(ExpectedAccountState.Active, stateAt("http://localhost:$port"))
    }

    @Test
    fun anotherPortSchemeOrHostIsAnotherOrigin() = runTest {
        val otherPort = if (port == 65_535) port - 1 else port + 1
        assertNotEquals(port, otherPort)
        for (endpoint in listOf("http://localhost:$otherPort", "http://localhost", "https://localhost:$port", "http://127.0.0.1:$port")) {
            assertEquals(ExpectedAccountState.InactiveCrossOrigin, stateAt(endpoint), endpoint)
        }
    }

    /** What `location.origin` is of a page without one (`file://`, a sandboxed frame), and of no location at all. */
    @Test
    fun aPageWithoutAnOriginOwnsNoService() = runTest {
        for (page in listOf("null", "")) {
            assertEquals(ExpectedAccountState.InactiveCrossOrigin, stateAt("http://localhost:$port", page), "'$page'")
        }
    }
}

@JsFun("() => window.location.port")
private external fun locationPort(): String
