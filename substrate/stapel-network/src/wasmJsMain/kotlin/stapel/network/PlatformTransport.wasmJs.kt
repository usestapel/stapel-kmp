package stapel.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import org.w3c.fetch.INCLUDE
import org.w3c.fetch.OMIT
import org.w3c.fetch.RequestCredentials
import stapel.network.internal.KtorTransport
import stapel.network.internal.loggableText
import stapel.result.TimeoutPhase
import stapel.result.TransportFailure
import kotlin.time.Clock

/**
 * The browser's `fetch` through Ktor's Js engine. Without [cookieOrigins] every request has
 * `credentials: "omit"`: the browser neither sends its cookies (nor HTTP auth) nor stores a `Set-Cookie` of
 * the response, so the bearer header is the only credential on the wire, as on the other platforms. With
 * [cookieOrigins] ([SessionMode.HttpOnlyCookies]) a request to one of them is sent with
 * `credentials: "include"` (the session's httpOnly cookies are sent and stored by the browser; the page never
 * reads them) and a mutation there carries [CSRF_HEADER]; every other origin stays `omit`. A cross-origin API
 * must answer CORS with `Access-Control-Allow-Credentials: true` and the page's origin for that to work.
 * Redirects are not followed (`redirect: "manual"`, Ktor's `followRedirects = false`): a redirect answers as
 * the browser's opaque status 0.
 *
 * What the browser does not allow, and the transport therefore cannot do: certificate pins (TLS belongs to
 * the browser; a non-empty [pins] is refused rather than ignored), setting `User-Agent` or `Sec-*` headers
 * (the browser drops them silently), per-phase connect and socket timeouts (only the whole-request limit
 * applies), upload progress on the wire, and reading a cross-origin response the server's CORS policy does
 * not expose (it fails as [TransportFailure.ConnectionFailed]).
 */
public actual fun platformTransport(
    pins: CertificatePins,
    cookieOrigins: CredentialOrigins,
    connections: ConnectionPolicy,
    clock: Clock?,
): HttpTransport {
    require(pins.isEmpty) { "certificate pinning is not available in a browser: TLS belongs to the browser" }
    val omit = browserTransport(BrowserCredentials.Omit)
    if (cookieOrigins.isEmpty) return omit
    return SessionCookieTransport(cookieOrigins, browserTransport(BrowserCredentials.Include), omit)
}

public actual fun platformImageClient(pins: CertificatePins, sameOriginCookies: Boolean): HttpClient {
    require(pins.isEmpty) { "certificate pinning is not available in a browser: TLS belongs to the browser" }
    return HttpClient(Js) {
        engine {
            if (!sameOriginCookies) configureRequest { credentials = RequestCredentials.OMIT }
        }
    }
}

/** The `credentials` mode of one engine. [SameOrigin] is the browser's default: only for the tests' inversion. */
internal enum class BrowserCredentials { Omit, Include, SameOrigin }

internal fun browserTransport(credentials: BrowserCredentials): HttpTransport {
    val engine = Js.create {
        when (credentials) {
            BrowserCredentials.Omit -> configureRequest { this.credentials = RequestCredentials.OMIT }
            BrowserCredentials.Include -> configureRequest { this.credentials = RequestCredentials.INCLUDE }
            BrowserCredentials.SameOrigin -> Unit
        }
    }
    return FetchFailures(KtorTransport(engine, ::classifyFetchFailure))
}

/**
 * A rejected `fetch` (network down, DNS, CORS refusal, a mixed-content block) reaches Kotlin as a
 * `kotlin.Error`, which [KtorTransport] does not treat as an I/O fault; it is one here. The browser does not
 * say whether the request left the machine, so it counts as sent.
 */
private class FetchFailures(private val inner: HttpTransport) : HttpTransport {
    override suspend fun send(request: WireRequest): WireOutcome = try {
        inner.send(request)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Error) {
        // The browser's own words ("Failed to fetch"): never a header, and a URL only up to its host.
        classifyFetchFailure(e).let { WireOutcome.Failure(it.error, it.requestSent, FailureCause(e::class.simpleName ?: "Error", loggableText(e.message), null)) }
    }

    override fun close() = inner.close()
}

internal fun classifyFetchFailure(e: Throwable): WireOutcome.Failure = when (e) {
    is HttpRequestTimeoutException -> WireOutcome.Failure(TransportFailure.Timeout(TimeoutPhase.Request, "request timeout"), true)
    else -> WireOutcome.Failure(TransportFailure.ConnectionFailed(e.message ?: e::class.simpleName), true)
}
