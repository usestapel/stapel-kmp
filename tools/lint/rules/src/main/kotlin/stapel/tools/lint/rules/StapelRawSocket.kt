package stapel.tools.lint.rules

import dev.detekt.api.Config

/**
 * `StapelRawSocket` (twin of `stapel/no-adhoc-socket`): a stream lives in `stapel-realtime`'s
 * `RealtimeClient` — backoff with jitter, terminal close codes, the resume cursor, ping/pong and the
 * 4401 refresh, once. A Ktor `webSocket(…)`, `NSURLSessionWebSocketTask`, an OkHttp `WebSocket` or a raw
 * socket elsewhere inherits none of it.
 */
public class StapelRawSocket(config: Config) : SeamRule(
    config,
    "A socket opened outside the realtime seam.",
    defaultImports = listOf(
        "io.ktor.client.plugins.websocket", "io.ktor.websocket", "okhttp3.WebSocket", "java.net.Socket",
        "platform.Foundation.NSURLSessionWebSocketTask", "platform.Network.nw_connection", "platform.Network.nw_ws", "platform.Network.nw_listener", "platform.posix.socket",
    ),
    defaultCalls = listOf("webSocket", "webSocketSession", "wss", "ws", "newWebSocket", "Socket", "webSocketTaskWithURL", "webSocketTaskWithRequest"),
    defaultReferences = listOf("NSURLSessionWebSocketTask"),
) {
    override val fix: String = "Open streams through stapel-realtime (RealtimeClient from the graph): one reconnect policy, " +
        "one resume cursor, one 4401 refresh."
}
