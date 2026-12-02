package stapel.realtime

import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorBadServerResponse
import platform.Foundation.NSURLErrorCannotConnectToHost
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Rule: on iOS a refused upgrade carries its HTTP status. The backend refuses before `accept` (no or bad
 * credential, not a participant) and a native client sees that as an HTTP answer instead of `101`;
 * `NSURLSessionWebSocketTask` reports it as `NSURLErrorBadServerResponse` with the response on the task.
 * The status must reach the realtime client as `Rejected`, or a stale token is retried with backoff forever
 * instead of being refreshed (measured against stapel-chat 0.13.0: Ktor's Darwin engine dropped it).
 */
class DarwinHandshakeTest {
    private val url = NSURL.URLWithString("ws://127.0.0.1/ws/chat/1")!!

    private fun response(status: Long): NSURLResponse =
        NSHTTPURLResponse(uRL = url, statusCode = status, HTTPVersion = "HTTP/1.1", headerFields = null)

    private fun error(code: Long) = NSError.errorWithDomain(NSURLErrorDomain, code, null)

    @Test
    fun aRefusedUpgradeIsRejectedWithTheResponseStatus() {
        assertEquals(SocketOpen.Rejected(403), darwinHandshakeOutcome(response(403), error(NSURLErrorBadServerResponse)))
        assertEquals(SocketOpen.Rejected(401), darwinHandshakeOutcome(response(401), error(NSURLErrorBadServerResponse)))
        assertEquals(SocketOpen.Rejected(502), darwinHandshakeOutcome(response(502), error(NSURLErrorBadServerResponse)))
    }

    @Test
    fun noResponseIsAFailureNotARefusal() {
        val outcome = darwinHandshakeOutcome(null, error(NSURLErrorCannotConnectToHost))
        assertIs<SocketOpen.Failed>(outcome)
        assertEquals("NSURLErrorDomain(${NSURLErrorCannotConnectToHost})", outcome.message)
        assertIs<SocketOpen.Failed>(darwinHandshakeOutcome(response(101), null))
    }
}
