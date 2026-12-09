package stapel.network

import io.ktor.client.engine.js.Js
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import org.w3c.fetch.OMIT
import org.w3c.fetch.RequestCredentials
import stapel.network.internal.KtorTransport
import stapel.result.TimeoutPhase
import stapel.result.TransportFailure

/**
 * The browser's `fetch` through Ktor's Js engine, with `credentials: "omit"`: the browser neither sends
 * its cookies (nor HTTP auth) nor stores a `Set-Cookie` of the response, so the bearer header is the only
 * credential on the wire, as on the other platforms. Redirects are not followed (`redirect: "manual"`, Ktor's
 * `followRedirects = false`): a redirect answers as the browser's opaque status 0.
 *
 * What the browser does not allow, and the transport therefore cannot do: certificate pins (TLS belongs to
 * the browser; a non-empty [pins] is refused rather than ignored), setting `User-Agent` or `Sec-*` headers
 * (the browser drops them silently), per-phase connect and socket timeouts (only the whole-request limit
 * applies), upload progress on the wire, and reading a cross-origin response the server's CORS policy does
 * not expose (it fails as [TransportFailure.ConnectionFailed]).
 */
public actual fun platformTransport(pins: CertificatePins): HttpTransport {
    require(pins.isEmpty) { "certificate pinning is not available in a browser: TLS belongs to the browser" }
    return browserTransport(omitCredentials = true)
}

/** [omitCredentials] = false is the browser's default (`same-origin`): only for the tests' inversion. */
internal fun browserTransport(omitCredentials: Boolean): HttpTransport {
    val engine = Js.create {
        if (omitCredentials) configureRequest { credentials = RequestCredentials.OMIT }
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
        classifyFetchFailure(e)
    }

    override fun close() = inner.close()
}

internal fun classifyFetchFailure(e: Throwable): WireOutcome.Failure = when (e) {
    is HttpRequestTimeoutException -> WireOutcome.Failure(TransportFailure.Timeout(TimeoutPhase.Request, "request timeout"), true)
    else -> WireOutcome.Failure(TransportFailure.ConnectionFailed(e.message ?: e::class.simpleName), true)
}
