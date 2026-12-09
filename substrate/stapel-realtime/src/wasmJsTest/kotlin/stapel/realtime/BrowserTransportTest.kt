package stapel.realtime

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class BrowserTransportTest {
    @Test
    fun aBrowserSocketFailsWithItsReasonInsteadOfConnectingWithoutTheCredential() = runTest {
        val open = platformRealtimeTransport().open(SocketRequest("wss://example.invalid/ws", mapOf("Authorization" to "Bearer t")))
        assertEquals(SocketOpen.Failed(BROWSER_SOCKET_UNSUPPORTED), open)
    }
}
