package stapel.realtime

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets

/** OkHttp on Android and desktop. The heartbeat is the server's (`ping` frames), not OkHttp's. */
public actual fun platformRealtimeTransport(): RealtimeTransport =
    KtorRealtimeTransport(HttpClient(OkHttp) { install(WebSockets) })
