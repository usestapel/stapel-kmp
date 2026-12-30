package stapel.network

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SessionCookieTransportTest {
    private class Recorder : HttpTransport {
        val seen = mutableListOf<WireRequest>()

        override suspend fun send(request: WireRequest): WireOutcome {
            seen += request
            return WireOutcome.Response(200, emptyList(), ByteArray(0))
        }

        override fun close() = Unit
    }

    @Test
    fun theApiOriginGoesWithCookiesAndItsMutationsCarryTheCsrfHeader() = runTest {
        val cookies = Recorder()
        val plain = Recorder()
        val transport = SessionCookieTransport(CredentialOrigins(setOf("https://api.example.com")), cookies, plain)
        transport.send(WireRequest("GET", "https://api.example.com/auth/api/v1/me/", emptyList()))
        transport.send(WireRequest("POST", "https://API.example.com:443/auth/api/v1/logout/", emptyList()))
        transport.send(WireRequest("POST", "https://cdn.example.com/upload", emptyList()))
        transport.send(WireRequest("GET", "https://api.example.com.evil.test/", emptyList()))
        assertEquals(listOf("GET", "POST"), cookies.seen.map { it.method })
        assertNull(cookies.seen[0].header(CSRF_HEADER), "a read carries no CSRF header")
        assertEquals(CSRF_HEADER_VALUE, cookies.seen[1].header(CSRF_HEADER))
        assertEquals(2, plain.seen.size, "another origin, and a host that only starts like the API's, go without cookies")
        plain.seen.forEach { assertNull(it.header(CSRF_HEADER)) }
    }

    @Test
    fun aDownloadKeepsAskingForTheBrowsersRedirects() = runTest {
        val cookies = Recorder()
        val transport = SessionCookieTransport(CredentialOrigins(setOf("https://api.example.com")), cookies, Recorder())
        transport.send(WireRequest("GET", "https://api.example.com/voice", emptyList(), browserFollowsRedirects = true))
        transport.send(WireRequest("GET", "https://api.example.com/me", emptyList()))
        assertEquals(listOf(true, false), cookies.seen.map { it.browserFollowsRedirects })
    }

    @Test
    fun onlyAGetMayAskForTheBrowsersRedirects() {
        for (method in listOf("POST", "PUT", "PATCH", "DELETE", "HEAD")) {
            assertFailsWith<IllegalArgumentException>(method) { WireRequest(method, "https://api.example.com/x", emptyList(), browserFollowsRedirects = true) }
        }
    }

    @Test
    fun aUrlParsersDisagreeOnGoesWithoutCookies() = runTest {
        val cookies = Recorder()
        val plain = Recorder()
        val transport = SessionCookieTransport(CredentialOrigins(setOf("https://api.example.com")), cookies, plain)
        val foreign = listOf(
            "https://evil.example\\@api.example.com/x",
            "https://user:pw@api.example.com/x",
            "http://api.example.com/x",
            "https://api.example.com:8443/x",
        )
        for (url in foreign) transport.send(WireRequest("POST", url, emptyList()))
        assertEquals(emptyList(), cookies.seen.map { it.url })
        assertEquals(foreign, plain.seen.map { it.url })
        plain.seen.forEach { assertNull(it.header(CSRF_HEADER)) }
    }
}
