package stapel.network

import stapel.result.TransportFailure
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class HandoverTest {
    /** Not `Offline`, which ends the call: not sent, so a read and a write are both tried again. */
    @Test
    fun aPhoneBetweenTwoNetworksKeepsItsAttempts() {
        for (e in listOf(UnknownHostException("api.example.com"), NoRouteToHostException("no route"))) {
            val failure = classifyOkHttpFailure(e, hasNetwork = { false })
            assertIs<TransportFailure.ConnectionFailed>(failure.error)
            assertEquals(false, failure.requestSent)
        }
    }
}
