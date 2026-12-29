@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.realtime

import stapel.config.urlForMessage
import stapel.network.CredentialTarget

/**
 * What "a socket" means to the realtime client: open one, read text messages until it closes, send text,
 * close. Injectable so the protocol is tested without a network (`stapel-realtime-testing`) and so an app
 * can wrap it. The platform implementation is [platformRealtimeTransport] (Ktor).
 */
public interface RealtimeTransport {
    /**
     * Opens one WebSocket for [request]; never throws for a refused or failed handshake. An exception says that this transport
     * cannot make it at all: the stream ends with [RealtimeRefusal.Protocol].
     */
    public suspend fun open(request: SocketRequest): SocketOpen
}

/**
 * One handshake, to a URL the app's credential origins admitted: it can only be built from a [CredentialTarget], so
 * neither a bearer nor the browser's ambient cookies go to another origin. The transport decides how [bearer] travels: a native transport sends the
 * `Authorization: Bearer` header (core's channel 1), the browser transport the `["bearer", <token>]`
 * `Sec-WebSocket-Protocol` pair (channel 2; a page cannot set a header on a WebSocket). Null = no bearer:
 * a socket of an app without sessions, or a cookie session ([stapel.network.SessionMode.HttpOnlyCookies]), whose httpOnly
 * cookies the browser attaches to the handshake itself (channel 4, admitted by the backend's origin gate).
 *
 * @param target where the socket opens (`CredentialOrigins.target(url)`), a `ws://` / `wss://` URL.
 * @property bearer the access token for the handshake, or null.
 */
public class SocketRequest(
    private val target: CredentialTarget,
    public val bearer: String? = null,
) {
    init {
        require(target.isSocket) { "not a ws(s) URL: ${urlForMessage(target.url)}" }
    }

    /** The absolute `ws://` / `wss://` URL. */
    public val url: String get() = target.url

    /** The handshake header line of [bearer], for a transport that can set headers; null without a bearer. */
    public val authorization: Pair<String, String>? get() = bearer?.let(target::authorization)

    /** Redacted: the bearer is never printed. */
    override fun toString(): String = "SocketRequest($url, bearer=${if (bearer == null) "none" else "***"})"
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
 * The platform transport: Ktor's WebSocket client over OkHttp on Android and desktop,
 * `NSURLSessionWebSocketTask` directly on iOS (Ktor's Darwin engine loses a refused upgrade's HTTP status,
 * which [SocketOpen.Rejected] needs), and the browser's `WebSocket` in a page. Native transports keep no
 * cookies and follow no redirect of the handshake (the browser follows none either): the credential travels in the `Authorization` header. In a browser the bearer, when there is one,
 * travels as the `["bearer", <token>]` subprotocol, and the page's cookies for the socket's host ride the
 * handshake as the browser sends them (a cookie session's only channel). A browser does not expose the HTTP
 * status of a refused upgrade: a socket that closes before it opened is [SocketOpen.Failed].
 */
public expect fun platformRealtimeTransport(): RealtimeTransport
