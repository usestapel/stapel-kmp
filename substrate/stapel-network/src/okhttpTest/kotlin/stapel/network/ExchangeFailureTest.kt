package stapel.network

import stapel.result.TransportFailure
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** What a call makes of an exception, with what OkHttp saw of the exchange. */
class ExchangeFailureTest {
    private fun shared(vararg seen: ExchangeSeen) = IOException("stream was reset").apply { seen.forEach(::addSuppressed) }

    /** Calls on one HTTP/2 connection can end with one exception, each adding what it saw. */
    @Test
    fun ofCallsThatShareAnExceptionTheWorstIsTaken() {
        for (order in listOf(listOf(false, true), listOf(true, false))) {
            val failure = classifyOkHttpFailure(shared(*order.map { ExchangeSeen(reused = it, written = it) }.toTypedArray()))
            assertEquals(true, failure.requestSent, "$order: a write must not go again")
            assertEquals(null, failure.cause?.connectionReused, "$order")
        }
        val alone = classifyOkHttpFailure(shared(ExchangeSeen(reused = true, written = false)))
        assertEquals(false, alone.requestSent)
        assertEquals(true, alone.cause?.connectionReused)
    }

    @Test
    fun aDeviceWithoutANetworkIsOfflineAndALocalServerThatIsDownIsNot() {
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
