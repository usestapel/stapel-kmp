package stapel.network

import stapel.result.TransportFailure
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class OfflineDesktopTest {
    @Test
    fun aDesktopWithoutANetworkIsOfflineAndALocalServerThatIsDownIsNot() {
        for (e in listOf(UnknownHostException("api.example.com"), NoRouteToHostException("no route"))) {
            val offline = classifyOkHttpFailure(e, hasNetwork = { false })
            assertIs<TransportFailure.Offline>(offline.error)
            assertEquals(false, offline.requestSent)
            assertIs<TransportFailure.ConnectionFailed>(classifyOkHttpFailure(e, hasNetwork = { true }).error)
        }
        assertIs<TransportFailure.ConnectionFailed>(classifyOkHttpFailure(ConnectException("refused"), hasNetwork = { false }).error)
        val written = NoRouteToHostException("lost").apply { addSuppressed(ExchangeSeen(reused = true, written = true)) }
        assertIs<TransportFailure.ConnectionFailed>(classifyOkHttpFailure(written, hasNetwork = { false }).error)
    }
}
