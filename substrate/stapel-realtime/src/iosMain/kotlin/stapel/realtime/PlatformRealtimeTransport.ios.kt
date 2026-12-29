package stapel.realtime

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionWebSocketCloseCode
import platform.Foundation.NSURLSessionWebSocketCloseCodeNormalClosure
import platform.Foundation.NSURLSessionWebSocketDelegateProtocol
import platform.Foundation.NSURLSessionWebSocketMessage
import platform.Foundation.NSURLSessionWebSocketTask
import platform.Foundation.setValue
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

/**
 * `NSURLSessionWebSocketTask` on iOS, without Ktor. Ktor's Darwin engine reports a refused upgrade as
 * `NSURLErrorBadServerResponse` and drops the task's HTTP response, so the status the realtime client needs
 * to tell "refused" from "unreachable" (the backend refuses before `accept` with HTTP 403) never arrives;
 * the task itself still holds it. Ephemeral session: no cookie storage, the credential travels in the
 * `Authorization` header. The heartbeat is the server's (`ping` frames).
 */
public actual fun platformRealtimeTransport(): RealtimeTransport = DarwinRealtimeTransport()

internal actual val handshakeCarriesHeaders: Boolean = true

/**
 * The outcome of a handshake that ended before the socket opened: the task's HTTP response, when the
 * server answered one, is a refused upgrade ([SocketOpen.Rejected]); no response is no answer
 * ([SocketOpen.Failed]).
 */
internal fun darwinHandshakeOutcome(response: NSURLResponse?, error: NSError?): SocketOpen {
    val status = (response as? NSHTTPURLResponse)?.statusCode?.toInt()
    return if (status != null && status != 101 && status in 300..599) {
        SocketOpen.Rejected(status)
    } else {
        SocketOpen.Failed(error?.let { "${it.domain}(${it.code})" } ?: "closed before open")
    }
}

/** What the session delegate saw for one task. */
private class TaskEvents {
    val opened = CompletableDeferred<Unit>()
    val finished = CompletableDeferred<NSError?>()
}

@OptIn(BetaInteropApi::class)
private class SocketDelegate : NSObject(), NSURLSessionWebSocketDelegateProtocol {
    private val tasks = MutableStateFlow<Map<ULong, TaskEvents>>(emptyMap())

    fun register(task: NSURLSessionTask): TaskEvents = TaskEvents().also { e -> tasks.update { it + (task.taskIdentifier to e) } }

    private fun events(task: NSURLSessionTask): TaskEvents? = tasks.value[task.taskIdentifier]

    override fun URLSession(session: NSURLSession, webSocketTask: NSURLSessionWebSocketTask, didOpenWithProtocol: String?) {
        events(webSocketTask)?.opened?.complete(Unit)
    }

    override fun URLSession(
        session: NSURLSession,
        webSocketTask: NSURLSessionWebSocketTask,
        didCloseWithCode: NSURLSessionWebSocketCloseCode,
        reason: NSData?,
    ) {
        events(webSocketTask)?.finished?.complete(null)
    }

    /** Refused: a redirected handshake would carry the credential along; the 3xx answers as a refused upgrade. */
    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        willPerformHTTPRedirection: NSHTTPURLResponse,
        newRequest: NSURLRequest,
        completionHandler: (NSURLRequest?) -> Unit,
    ) {
        completionHandler(null)
    }

    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
        events(task)?.finished?.complete(didCompleteWithError)
        tasks.update { it - task.taskIdentifier }
    }
}

private class DarwinRealtimeTransport : RealtimeTransport {
    private val delegate = SocketDelegate()
    private val session: NSURLSession = NSURLSession.sessionWithConfiguration(
        NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
            HTTPCookieStorage = null
            HTTPShouldSetCookies = false
        },
        delegate = delegate,
        delegateQueue = null,
    )

    override suspend fun open(request: SocketRequest): SocketOpen {
        val url = NSURL.URLWithString(request.url) ?: return SocketOpen.Failed("invalid url")
        val urlRequest = NSMutableURLRequest(uRL = url)
        request.authorization?.let { (name, value) -> urlRequest.setValue(value, forHTTPHeaderField = name) }
        val task = session.webSocketTaskWithRequest(urlRequest)
        val events = delegate.register(task)
        task.resume()
        val opened = try {
            select<Boolean> {
                events.opened.onAwait { true }
                events.finished.onAwait { false }
            }
        } catch (e: CancellationException) {
            task.cancel()
            throw e
        }
        if (!opened) return darwinHandshakeOutcome(task.response, events.finished.await())
        return SocketOpen.Opened(DarwinSocket(task, events))
    }
}

private class DarwinSocket(private val task: NSURLSessionWebSocketTask, private val events: TaskEvents) : RealtimeSocket {
    private var closed: SocketEvent.Closed? = null

    @OptIn(ExperimentalForeignApi::class)
    override suspend fun receive(): SocketEvent {
        closed?.let { return it }
        val text: String? = suspendCancellableCoroutine { cont ->
            task.receiveMessageWithCompletionHandler { message: NSURLSessionWebSocketMessage?, error: NSError? ->
                val body = if (error != null || message == null) {
                    null
                } else {
                    message.string ?: message.data?.let { d -> d.bytes?.readBytes(d.length.toInt())?.decodeToString() } ?: ""
                }
                cont.resume(body)
            }
        }
        if (text != null) return SocketEvent.Text(text)
        // The close code is set when the close frame is processed; give the delegate a moment to see it.
        withTimeoutOrNull(2.seconds) { events.finished.await() }
        val code = task.closeCode.toInt().takeIf { it != 0 }
        val reason = task.closeReason?.let { d -> readUtf8(d) }?.takeIf { it.isNotEmpty() }
        return SocketEvent.Closed(code, reason).also { closed = it }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun readUtf8(data: NSData): String? = data.bytes?.readBytes(data.length.toInt())?.decodeToString()

    override suspend fun send(text: String): Boolean {
        if (closed != null) return false
        return suspendCancellableCoroutine { cont ->
            task.sendMessage(NSURLSessionWebSocketMessage(string = text)) { error: NSError? -> cont.resume(error == null) }
        }
    }

    override suspend fun close() {
        task.cancelWithCloseCode(NSURLSessionWebSocketCloseCodeNormalClosure, reason = null)
    }
}
