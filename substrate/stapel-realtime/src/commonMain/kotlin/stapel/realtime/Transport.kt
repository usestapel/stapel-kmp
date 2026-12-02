package stapel.realtime

/**
 * What "a socket" means to the realtime client: open one, read text messages until it closes, send text,
 * close. Injectable so the protocol is tested without a network (`stapel-realtime-testing`) and so an app
 * can wrap it. The platform implementation is [platformRealtimeTransport] (Ktor).
 */
public interface RealtimeTransport {
    /** Opens one WebSocket for [request]; never throws for a refused or failed handshake. */
    public suspend fun open(request: SocketRequest): SocketOpen
}

/**
 * One handshake.
 *
 * @property url the absolute `ws://` / `wss://` URL.
 * @property headers handshake headers (the realtime client sets `Authorization: Bearer …`).
 */
public class SocketRequest(
    public val url: String,
    public val headers: Map<String, String>,
) {
    /** Redacted: the headers carry the credential. */
    override fun toString(): String = "SocketRequest($url, headers=${headers.keys})"
}

/** The outcome of [RealtimeTransport.open]. */
public sealed interface SocketOpen {
    /** The upgrade succeeded. */
    public class Opened(
        /** The open socket. */
        public val socket: RealtimeSocket,
    ) : SocketOpen

    /**
     * The server answered the upgrade with an HTTP status instead of `101`. A backend that closes before
     * `websocket.accept` (core's credential gate: 4401; a first-connect `authorize()` refusal: 4403) reaches
     * a native client this way, usually as HTTP 403, and the application close code is lost.
     */
    public data class Rejected(
        /** The HTTP status of the refused upgrade. */
        val status: Int,
    ) : SocketOpen

    /** No answer: DNS, TLS, connection refused, timeout. */
    public data class Failed(
        /** Diagnostic text; never shown to a person and never holds the credential. */
        val message: String?,
    ) : SocketOpen
}

/** One open socket. */
public interface RealtimeSocket {
    /** The next inbound event; [SocketEvent.Closed] once, then the socket is done. */
    public suspend fun receive(): SocketEvent

    /** Sends one text message; returns false when the socket is already closed. */
    public suspend fun send(text: String): Boolean

    /** Closes the socket with a normal closure. Idempotent. */
    public suspend fun close()
}

/** An inbound socket event. */
public sealed interface SocketEvent {
    /** One text message. */
    public class Text(
        /** The message body. */
        public val text: String,
    ) : SocketEvent

    /** The socket closed; [code] is null when the connection died without a close frame. */
    public data class Closed(
        /** The WebSocket close code, or null. */
        val code: Int?,
        /** The close reason the server gave, or null. */
        val reason: String?,
    ) : SocketEvent
}

/**
 * The platform transport: Ktor's WebSocket client over OkHttp on Android and desktop, and
 * `NSURLSessionWebSocketTask` directly on iOS (Ktor's Darwin engine loses a refused upgrade's HTTP status,
 * which [SocketOpen.Rejected] needs). No cookie storage: the credential travels in the `Authorization`
 * header the realtime client sets.
 */
public expect fun platformRealtimeTransport(): RealtimeTransport
