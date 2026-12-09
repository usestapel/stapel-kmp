package stapel.realtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel

/**
 * The browser's `WebSocket`. A page cannot set a header on a socket, so [SocketRequest.bearer] travels as the
 * `["bearer", <token>]` subprotocol pair (the backend's channel 2); the server must select the `bearer`
 * protocol in its answer, or the browser fails the handshake. Without a bearer the socket is opened with no
 * subprotocol and the browser attaches the page's cookies for the socket's host (a cookie session; the backend
 * admits it by the `Origin` header).
 *
 * What a browser does not tell a page: the HTTP status of a refused upgrade (a backend that closes before
 * `accept` answers 403; the page sees only a close with 1006 before `open`) and the reason a connection failed.
 * Both are [SocketOpen.Failed]: the realtime client backs off and retries, as it does for an unreachable server.
 */
public actual fun platformRealtimeTransport(): RealtimeTransport = BrowserRealtimeTransport

internal object BrowserRealtimeTransport : RealtimeTransport {
    override suspend fun open(request: SocketRequest): SocketOpen {
        // A browser resolves a relative or http(s) URL against the page; the contract is an absolute ws(s) URL.
        if (!request.url.startsWith("ws://") && !request.url.startsWith("wss://")) return SocketOpen.Failed("not a ws(s) url")
        val events = Channel<SocketEvent>(Channel.UNLIMITED)
        val opened = CompletableDeferred<Boolean>()
        val socket = openBrowserSocket(
            request.url,
            request.bearer,
            onOpen = { opened.complete(true) },
            onText = { text -> events.trySend(SocketEvent.Text(text)) },
            onClose = { code, reason ->
                if (!opened.isCompleted) {
                    events.trySend(SocketEvent.Closed(code, reason.ifEmpty { null }))
                    opened.complete(false)
                } else {
                    events.trySend(SocketEvent.Closed(code.takeIf { it != ABNORMAL_CLOSURE }, reason.ifEmpty { null }))
                }
                events.close()
            },
        ) ?: return SocketOpen.Failed("invalid socket url")
        val ok = try {
            opened.await()
        } catch (e: CancellationException) {
            closeBrowserSocket(socket)
            throw e
        }
        if (!ok) {
            val closed = events.tryReceive().getOrNull() as? SocketEvent.Closed
            return SocketOpen.Failed("closed before open (${closed?.code ?: ABNORMAL_CLOSURE})")
        }
        return SocketOpen.Opened(BrowserSocket(socket, events))
    }
}

private class BrowserSocket(private val socket: JsAny, private val events: Channel<SocketEvent>) : RealtimeSocket {
    private var closed: SocketEvent.Closed? = null

    override suspend fun receive(): SocketEvent {
        closed?.let { return it }
        val event = events.receiveCatching().getOrNull() ?: SocketEvent.Closed(null, null)
        if (event is SocketEvent.Closed) closed = event
        return event
    }

    override suspend fun send(text: String): Boolean = closed == null && sendBrowserSocket(socket, text)

    override suspend fun close() {
        closeBrowserSocket(socket)
    }
}

/** The code a browser reports when the connection died without a close frame. */
private const val ABNORMAL_CLOSURE = 1006

@JsFun(
    """(url, bearer, onOpen, onText, onClose) => {
    let ws;
    try {
        ws = bearer === null ? new WebSocket(url) : new WebSocket(url, ['bearer', bearer]);
    } catch (e) {
        return null;
    }
    ws.binaryType = 'arraybuffer';
    ws.onopen = () => onOpen();
    ws.onmessage = (e) => onText(typeof e.data === 'string' ? e.data : new TextDecoder().decode(e.data));
    ws.onclose = (e) => onClose(e.code, e.reason || '');
    ws.onerror = () => {};
    return ws;
}""",
)
private external fun openBrowserSocket(
    url: String,
    bearer: String?,
    onOpen: () -> Unit,
    onText: (String) -> Unit,
    onClose: (Int, String) -> Unit,
): JsAny?

@JsFun("(ws, text) => { if (ws.readyState !== 1) return false; try { ws.send(text); return true; } catch (e) { return false; } }")
private external fun sendBrowserSocket(socket: JsAny, text: String): Boolean

@JsFun("(ws) => { try { if (ws.readyState < 2) ws.close(1000); } catch (e) {} }")
private external fun closeBrowserSocket(socket: JsAny)
