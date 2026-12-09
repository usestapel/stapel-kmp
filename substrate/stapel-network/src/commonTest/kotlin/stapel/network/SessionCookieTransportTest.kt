package stapel.network

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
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
        val transport = SessionCookieTransport(setOf("https://api.example.com"), cookies, plain)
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
    fun originsAreNormalised() {
        assertEquals("https://a.example", originOf("https://A.example:443/x?y"))
        assertEquals("http://localhost:8080", originOf("http://localhost:8080/x"))
        assertEquals("http://h", originOf("http://user@h:80/"))
        assertNull(originOf("/relative"))
    }
}
