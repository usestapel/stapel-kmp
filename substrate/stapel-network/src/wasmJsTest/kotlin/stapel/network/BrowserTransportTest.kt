package stapel.network

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.result.TransportFailure
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Against the Karma server's `/stapel-test/echo` (gradle/karma.config.d/stapel.js): it answers with the
// request it received and sets a cookie. The test page is same-origin with it, which is the sharp case:
// `fetch`'s default (`credentials: "same-origin"`) would send the page's cookies there.

@JsFun("() => window.location.origin")
private external fun origin(): String

@JsFun("(c) => { document.cookie = c; }")
private external fun setCookie(cookie: String)

@JsFun("() => document.cookie")
private external fun cookies(): String

@JsFun(
    """() => { document.cookie.split(';').forEach(c => {
        const name = c.split('=')[0].trim();
        if (name) document.cookie = name + '=; Max-Age=0; Path=/';
    }); }""",
)
private external fun clearCookies()

class BrowserTransportTest {
    private val echo get() = origin() + "/stapel-test/echo"

    @BeforeTest
    fun pageHasACookie() {
        clearCookies()
        setCookie("stapel_page=present; Path=/; SameSite=Lax")
        assertTrue(cookies().contains("stapel_page=present"), "the page can hold a cookie: ${cookies()}")
    }

    @AfterTest
    fun cleanUp() = clearCookies()

    private fun requestHeaders(response: WireOutcome): JsonObject {
        assertIs<WireOutcome.Response>(response, "the echo server answers: $response")
        assertEquals(200, response.status)
        return Json.parseToJsonElement(response.body.decodeToString()).jsonObject["headers"]!!.jsonObject
    }

    @Test
    fun theTransportSendsNoCookieAndStoresNone() = runTest {
        val transport = platformTransport()
        val response = transport.send(WireRequest("GET", echo, listOf("Authorization" to "Bearer t0ken")))
        val headers = requestHeaders(response)
        assertNull(headers["cookie"], "credentials omit: the page's cookie must not reach the server ($headers)")
        assertEquals("Bearer t0ken", headers["authorization"]?.jsonPrimitive?.content)
        assertFalse(cookies().contains("stapel_echo"), "the response's Set-Cookie must not be stored: ${cookies()}")
        assertNull((response as WireOutcome.Response).header("Set-Cookie"))
        transport.close()
    }

    @Test
    fun theHarnessSeesTheCookieOfTheBrowserDefault() = runTest {
        // Inversion: with fetch's default credentials the same request carries the cookie, so the test above
        // would see one if the transport leaked it.
        val transport = browserTransport(omitCredentials = false)
        val headers = requestHeaders(transport.send(WireRequest("GET", echo, emptyList())))
        assertTrue(headers["cookie"]?.jsonPrimitive?.content.orEmpty().contains("stapel_page=present"), "$headers")
        transport.close()
    }

    @Test
    fun aBodyAndItsContentTypeReachTheServer() = runTest {
        val transport = platformTransport()
        val response = transport.send(
            WireRequest("POST", echo, listOf("X-Request-Id" to "r-1"), WireBody.Bytes("""{"a":1}""".encodeToByteArray(), "application/json")),
        )
        assertIs<WireOutcome.Response>(response)
        val echoed = Json.parseToJsonElement(response.body.decodeToString()).jsonObject
        assertEquals("POST", echoed["method"]?.jsonPrimitive?.content)
        assertEquals("""{"a":1}""", echoed["body"]?.jsonPrimitive?.content)
        val headers = echoed["headers"]!!.jsonObject
        assertEquals("application/json", headers["content-type"]?.jsonPrimitive?.content)
        assertEquals("r-1", headers["x-request-id"]?.jsonPrimitive?.content)
        transport.close()
    }

    @Test
    fun anUnreachableServerIsAConnectionFailureNotAThrow() = runTest {
        val transport = platformTransport()
        // Port 9 (discard) on loopback: nothing listens there, the connection is refused.
        val outcome = transport.send(WireRequest("GET", "http://127.0.0.1:9/", emptyList()))
        assertIs<WireOutcome.Failure>(outcome)
        assertIs<TransportFailure.ConnectionFailed>(outcome.error)
        assertTrue(outcome.requestSent, "the browser does not say whether the request left; unknown counts as sent")
        transport.close()
    }

    @Test
    fun certificatePinsAreRefusedNotIgnored() {
        assertFailsWith<IllegalArgumentException> {
            platformTransport(CertificatePins.Builder().pin("example.com", "sha256/AAAA", "sha256/BBBB").build())
        }
    }
}
