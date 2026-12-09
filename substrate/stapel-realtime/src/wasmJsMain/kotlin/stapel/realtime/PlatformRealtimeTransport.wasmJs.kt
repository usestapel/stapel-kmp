package stapel.realtime

/**
 * Not available in a browser yet: a page cannot set handshake headers on a `WebSocket`, so the
 * `Authorization` header [SocketRequest.headers] carries never reaches the server. The browser transport
 * needs the credential in the `["bearer", <jwt>]` subprotocol (which the backend accepts) and the realtime
 * client's handshake to put it there. Until then every open answers [SocketOpen.Failed] with that reason,
 * so the client backs off like after any unreachable server instead of connecting unauthenticated.
 */
public actual fun platformRealtimeTransport(): RealtimeTransport = NoBrowserRealtimeTransport

internal object NoBrowserRealtimeTransport : RealtimeTransport {
    override suspend fun open(request: SocketRequest): SocketOpen = SocketOpen.Failed(BROWSER_SOCKET_UNSUPPORTED)
}

internal const val BROWSER_SOCKET_UNSUPPORTED: String =
    "the browser realtime transport is not implemented: a page cannot send the Authorization header on a WebSocket"
