package stapel.network

import io.ktor.client.request.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.seconds

class ImageClientWireTest {
    @Test
    fun theImageClientSendsNoCredentialOfItsOwnAndFollowsRedirects() = runTest(timeout = 60.seconds) {
        withContext(Dispatchers.Default) {
            val server = WireServer.start()
            try {
                cookieKeepingTestTransport().use { it.send(WireRequest("GET", "${server.base}/set-cookie", emptyList())) }
                platformImageClient().use { client ->
                    client.get("${server.base}/set-cookie")
                    assertEquals(200, client.get("${server.base}/redirect").status.value)
                }
                val seen = server.seen().drop(1)
                assertEquals(listOf("/set-cookie", "/redirect", "/echo"), seen.map { it.path })
                for (request in seen) {
                    assertFalse(request.has("Cookie"), "$engineName sent a Cookie header: ${request.header("Cookie")}")
                    assertFalse(request.has("Authorization"), "$engineName sent an Authorization header")
                }
            } finally {
                server.stop()
            }
        }
    }
}
