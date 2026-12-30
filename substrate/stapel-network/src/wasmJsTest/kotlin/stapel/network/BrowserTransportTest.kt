package stapel.network

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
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
        val transport = browserTransport(BrowserCredentials.SameOrigin)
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
    fun cookieModeSendsAndKeepsTheSessionCookiesOnlyForTheApiOrigin() = runTest {
        val transport = platformTransport(cookieOrigins = CredentialOrigins(setOf(origin()), allowCleartext = true))
        // The fake backend sets an httpOnly session cookie and a readable hint.
        val login = transport.send(WireRequest("POST", origin() + "/stapel-test/session/login", emptyList()))
        assertIs<WireOutcome.Response>(login)
        assertEquals(200, login.status)
        assertFalse(cookies().contains("stapel_test_jwt"), "the session cookie is httpOnly: the page cannot read it (${cookies()})")
        assertTrue(cookies().contains("stapel_test_hint=1"), "the readable hint was stored: ${cookies()}")
        // The browser sends the stored httpOnly cookie back to the API origin.
        val me = transport.send(WireRequest("GET", origin() + "/stapel-test/session/me", emptyList()))
        assertIs<WireOutcome.Response>(me)
        assertEquals(200, me.status, me.body.decodeToString())
        val answer = Json.parseToJsonElement(me.body.decodeToString()).jsonObject
        assertTrue(answer["jwt"]?.jsonPrimitive?.content.orEmpty().isNotEmpty())
        assertEquals("null", answer["csrf"].toString(), "a GET carries no CSRF header")
        // A mutation to the API origin carries the CSRF header; logout clears the cookies.
        val logout = transport.send(WireRequest("POST", origin() + "/stapel-test/session/logout", emptyList()))
        assertIs<WireOutcome.Response>(logout)
        assertEquals(CSRF_HEADER_VALUE, Json.parseToJsonElement(logout.body.decodeToString()).jsonObject["csrf"]?.jsonPrimitive?.content)
        val after = transport.send(WireRequest("GET", origin() + "/stapel-test/session/me", emptyList()))
        assertIs<WireOutcome.Response>(after)
        assertEquals(401, after.status, "the server's Max-Age=0 removed the session cookie")
        transport.close()
    }

    @Test
    fun cookieModeOmitsCredentialsForEveryOtherOrigin() = runTest {
        val other = secondOrigin()
        val transport = platformTransport(cookieOrigins = CredentialOrigins(setOf(origin()), allowCleartext = true))
        val headers = requestHeaders(transport.send(WireRequest("POST", "$other/echo", emptyList())))
        assertNull(headers["cookie"], "another origin gets no cookie although its CORS admits credentials ($headers)")
        assertNull(headers["x-requested-with"], "nor the CSRF header ($headers)")
        assertFalse(cookies().contains("stapel_second"), "its Set-Cookie is not stored: ${cookies()}")
        transport.close()
    }

    @Test
    fun theHarnessSeesCookiesAtTheSecondOriginWhenCredentialsAreIncluded() = runTest {
        // Inversion of the test above: the same request with credentials included carries the page's cookie.
        val transport = browserTransport(BrowserCredentials.Include)
        val headers = requestHeaders(transport.send(WireRequest("GET", secondOrigin() + "/echo", emptyList())))
        assertTrue(headers["cookie"]?.jsonPrimitive?.content.orEmpty().contains("stapel_page=present"), "$headers")
        transport.close()
    }

    private suspend fun secondOrigin(): String {
        val transport = platformTransport()
        val ports = transport.send(WireRequest("GET", origin() + "/stapel-test/ports", emptyList()))
        assertIs<WireOutcome.Response>(ports)
        val port = Json.parseToJsonElement(ports.body.decodeToString()).jsonObject["http"]!!.jsonPrimitive.content
        transport.close()
        assertTrue(port != "0", "the second origin is listening")
        return "http://localhost:$port"
    }

    private fun media(case: String, route: String) = origin() + "/stapel-test/media/$case/$route"

    private fun download(url: String) = WireRequest("GET", url, listOf("Authorization" to "Bearer t0ken"), browserFollowsRedirects = true)

    /** What the file route received for [case]: `origin method authorization cookie asked`, in order. */
    private suspend fun seen(case: String): List<JsonObject> = platformTransport().use { transport ->
        val answer = assertIs<WireOutcome.Response>(transport.send(WireRequest("GET", media(case, "seen"), emptyList())))
        Json.parseToJsonElement(answer.body.decodeToString()).jsonArray.map { it.jsonObject }
    }

    private fun JsonObject.text(name: String): String? = getValue(name).jsonPrimitive.contentOrNull

    @Test
    fun aDownloadFollowsARelativeRedirectOnThePagesOrigin() = runTest {
        platformTransport().use { transport ->
            val outcome = assertIs<WireOutcome.Response>(transport.send(download(media("n-link", "link"))))
            assertEquals(200, outcome.status, "the browser followed the redirect")
            assertEquals("audio/webm", outcome.header("Content-Type"))
            assertEquals(8, outcome.body.size)
        }
        val file = seen("n-link").single()
        assertEquals("Bearer t0ken", file.text("authorization"), "the same origin keeps the bearer")
        assertNull(file.text("cookie"), "a bearer session sends no cookie")
    }

    @Test
    fun anApiCallStillFollowsNoRedirect() = runTest {
        platformTransport().use { transport ->
            val outcome = assertIs<WireOutcome.Response>(transport.send(WireRequest("GET", media("n-api", "link"), emptyList())))
            assertEquals(0, outcome.status, "the browser's opaque answer")
        }
        assertEquals(emptyList(), seen("n-api"), "the target was never asked")
    }

    @Test
    fun aRedirectToAnotherOriginTakesNoBearerAndNoCookie() = runTest {
        val transports = mapOf(
            "n-away-bearer" to platformTransport(),
            "n-away-cookies" to platformTransport(cookieOrigins = CredentialOrigins(setOf(origin()), allowCleartext = true)),
        )
        // The route does record a bearer: one sent there directly is seen.
        platformTransport().use { it.send(download(secondOrigin() + "/media/n-control/file")) }
        assertEquals("Bearer t0ken", seen("n-control").last().text("authorization"))
        for ((case, transport) in transports) {
            val outcome = transport.use { it.send(download(media(case, "away"))) }
            assertEquals(200, assertIs<WireOutcome.Response>(outcome, case).status, case)
            val received = seen(case)
            println("stapel-network second origin after a redirect ($case): $received")
            assertTrue(received.isNotEmpty() && received.all { it.text("origin") == "second" }, "$received")
            for (request in received) {
                assertNull(request.text("authorization"), "$case: the bearer reached another origin: $request")
                assertNull(request.text("cookie"), "$case: a cookie reached another origin: $request")
                assertFalse(request.text("asked").orEmpty().contains("authorization", ignoreCase = true), "$case: $request")
            }
        }
    }

    @Test
    fun cookieModeSendsThePagesCookiesWithADownloadOfItsOwnOrigin() = runTest {
        platformTransport(cookieOrigins = CredentialOrigins(setOf(origin()), allowCleartext = true)).use { transport ->
            val request = WireRequest("GET", media("n-cookie", "link"), emptyList(), browserFollowsRedirects = true)
            assertEquals(200, assertIs<WireOutcome.Response>(transport.send(request)).status)
        }
        assertTrue(seen("n-cookie").single().text("cookie").orEmpty().contains("stapel_page=present"))
    }

    @Test
    fun certificatePinsAreRefusedNotIgnored() {
        assertFailsWith<IllegalArgumentException> {
            platformTransport(CertificatePins.Builder().pin("example.com", "sha256/AAAA", "sha256/BBBB").build())
        }
    }

    @Test
    fun theImageClientSendsNoCookieUnlessTheSessionIsCookies() = runTest {
        suspend fun cookieHeader(sameOriginCookies: Boolean): String? = platformImageClient(sameOriginCookies = sameOriginCookies).use { client ->
            val answer = Json.parseToJsonElement(client.get(echo).bodyAsText()).jsonObject
            answer["headers"]!!.jsonObject["cookie"]?.jsonPrimitive?.content
        }
        assertNull(cookieHeader(sameOriginCookies = false))
        assertTrue(cookieHeader(sameOriginCookies = true)!!.contains("stapel_page=present"))
    }

    @Test
    fun theImageClientRefusesPinsABrowserCannotKeep() {
        val pins = CertificatePins.Builder().pin("api.example.com", "sha256/a", "sha256/b").build()
        assertFailsWith<IllegalArgumentException> { platformImageClient(pins) }
    }
}
