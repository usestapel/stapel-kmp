package stapel.network

/**
 * The cookie scope of [stapel.network.SessionMode.HttpOnlyCookies] over two transports an app supplies: a
 * request to one of [origins] goes through [withCookies] (a transport that keeps the session cookies) and, when
 * it is a mutation, carries [CSRF_HEADER]; every other request goes through [withoutCookies] unchanged. The
 * browser's `platformTransport` is built from it; an app that binds its own [HttpTransport] in cookie mode
 * wraps it the same way.
 */
public fun cookieScopedTransport(origins: CredentialOrigins, withCookies: HttpTransport, withoutCookies: HttpTransport): HttpTransport =
    SessionCookieTransport(origins, withCookies, withoutCookies)

/**
 * The cookie scope of [stapel.network.SessionMode.HttpOnlyCookies]: a request to one of [origins] goes through
 * [withCookies] (the browser sends and stores the session cookies) and, when it is a mutation, carries the CSRF
 * header; every other request goes through [withoutCookies] unchanged.
 */
internal class SessionCookieTransport(
    private val origins: CredentialOrigins,
    private val withCookies: HttpTransport,
    private val withoutCookies: HttpTransport,
) : HttpTransport {
    override suspend fun send(request: WireRequest): WireOutcome {
        val target = origins.target(request.url) ?: return withoutCookies.send(request)
        val mutation = request.method.uppercase() !in SAFE_METHODS
        @Suppress("StapelCredentialHeader") // reads whether the header is there; the target builds it
        val headers = if (!mutation || request.header(CSRF_HEADER) != null) request.headers else request.headers + target.csrf()
        return withCookies.send(
            WireRequest(request.method, target.url, headers, request.body, request.timeouts, request.onUpload, request.browserFollowsRedirects),
        )
    }

    override fun close() {
        withCookies.close()
        withoutCookies.close()
    }

    private companion object {
        val SAFE_METHODS = setOf("GET", "HEAD", "OPTIONS")
    }
}
