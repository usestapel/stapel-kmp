package stapel.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.cookies.HttpCookies
import okhttp3.CertificatePinner
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import stapel.network.internal.KtorTransport
import stapel.network.internal.causeOf
import stapel.result.TimeoutPhase
import stapel.result.TransportFailure
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.time.Clock

public actual fun platformTransport(
    pins: CertificatePins,
    cookieOrigins: CredentialOrigins,
    connections: ConnectionPolicy,
    clock: Clock?,
): HttpTransport {
    require(cookieOrigins.isEmpty) { NO_COOKIE_JAR }
    return okHttpTransport(pins, connections = connections, clock = clock)
}

public actual fun platformImageClient(pins: CertificatePins, sameOriginCookies: Boolean): HttpClient {
    val hardened = OkHttpClient.Builder().apply { harden(pins) }.build()
    return HttpClient(OkHttp) { engine { preconfigured = hardened } }
}

/** What every client of this library does on OkHttp: no redirects of its own, no cookies, no cache, [pins]. */
private fun OkHttpClient.Builder.harden(pins: CertificatePins) {
    followRedirects(false)
    followSslRedirects(false)
    cookieJar(CookieJar.NO_COOKIES)
    cache(null)
    if (!pins.isEmpty) {
        val pinner = CertificatePinner.Builder()
        for ((host, set) in pins.byHost) pinner.add(host, *set.toTypedArray())
        certificatePinner(pinner.build())
    }
}

/**
 * [hardened] = false keeps Ktor's engine defaults (OkHttp's `retryOnConnectionFailure(true)`), and
 * [ktorCookies] installs Ktor's cookie plug-in; both exist only so the wire tests can show their
 * harness detects what the hardened transport forbids. [extra] is what a test server needs of the client.
 */
internal fun okHttpTransport(
    pins: CertificatePins,
    hardened: Boolean = true,
    ktorCookies: Boolean = false,
    connections: ConnectionPolicy = ConnectionPolicy(),
    clock: Clock? = null,
    extra: OkHttpClient.Builder.() -> Unit = {},
): HttpTransport {
    val engine = OkHttp.create {
        if (!hardened) return@create
        config {
            retryOnConnectionFailure(false)
            harden(pins)
            keepConnections(connections, clock)
            extra()
        }
    }
    return KtorTransport(engine, ::classifyOkHttpFailure) { if (ktorCookies) install(HttpCookies) }
}

/** The failure of [e], with what OkHttp saw of the exchange: no request line written is a request provably not sent. */
internal fun classifyOkHttpFailure(e: Throwable): WireOutcome.Failure {
    val failure = classifyByType(e)
    val seen = generateSequence(e) { it.cause }.take(MAX_CAUSES).firstNotNullOfOrNull { c -> c.suppressed.firstNotNullOfOrNull { it as? ExchangeSeen } }
    return WireOutcome.Failure(failure.error, failure.requestSent && seen?.written != false, causeOf(e, seen?.reused))
}

private const val MAX_CAUSES = 8

private fun classifyByType(e: Throwable): WireOutcome.Failure = when (e) {
    is HttpRequestTimeoutException -> WireOutcome.Failure(TransportFailure.Timeout(TimeoutPhase.Request, "request timeout"), true)
    is ConnectTimeoutException -> WireOutcome.Failure(TransportFailure.Timeout(TimeoutPhase.Connect, "connect timeout"), false)
    // Ktor's SocketTimeoutException is java.net.SocketTimeoutException on the JVM.
    is SocketTimeoutException ->
        if (e.message.orEmpty().contains("connect", ignoreCase = true)) {
            WireOutcome.Failure(TransportFailure.Timeout(TimeoutPhase.Connect, "connect timeout"), false)
        } else {
            WireOutcome.Failure(TransportFailure.Timeout(TimeoutPhase.Socket, "socket timeout"), true)
        }
    is SSLPeerUnverifiedException ->
        if (e.message.orEmpty().contains("pinning", ignoreCase = true)) {
            WireOutcome.Failure(TransportFailure.TlsRejected(pinMismatch = true, "certificate pin mismatch"), false)
        } else {
            WireOutcome.Failure(TransportFailure.TlsRejected(pinMismatch = false, e::class.simpleName), false)
        }
    is SSLHandshakeException -> WireOutcome.Failure(TransportFailure.TlsRejected(pinMismatch = false, e::class.simpleName), false)
    is UnknownHostException, is ConnectException, is NoRouteToHostException ->
        WireOutcome.Failure(TransportFailure.ConnectionFailed(e::class.simpleName), false)
    else -> WireOutcome.Failure(TransportFailure.ConnectionFailed(e::class.simpleName), true)
}
