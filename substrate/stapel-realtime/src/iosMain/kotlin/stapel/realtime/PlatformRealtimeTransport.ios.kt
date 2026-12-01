package stapel.realtime

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.websocket.WebSockets

/** Darwin (`NSURLSessionWebSocketTask`) on iOS. The heartbeat is the server's (`ping` frames). */
public actual fun platformRealtimeTransport(): RealtimeTransport =
    KtorRealtimeTransport(HttpClient(Darwin) { install(WebSockets) })
