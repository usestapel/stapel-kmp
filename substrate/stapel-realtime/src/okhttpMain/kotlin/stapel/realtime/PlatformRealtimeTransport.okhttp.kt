package stapel.realtime

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import okhttp3.CookieJar

/** OkHttp on Android and desktop, without a cookie jar: the bearer is the only credential. The heartbeat is the server's (`ping` frames), not OkHttp's. */
public actual fun platformRealtimeTransport(): RealtimeTransport =
    KtorRealtimeTransport(
        HttpClient(OkHttp) {
            engine { config { cookieJar(CookieJar.NO_COOKIES) } }
            install(WebSockets)
        },
    )

internal actual val handshakeCarriesHeaders: Boolean = true
