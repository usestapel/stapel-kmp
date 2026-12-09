package stapel.network


/**
 * The cookie scope of [stapel.network.SessionMode.HttpOnlyCookies] over two transports an app supplies: a
 * request to one of [origins] goes through [withCookies] (a transport that keeps the session cookies) and, when
 * it is a mutation, carries [CSRF_HEADER]; every other request goes through [withoutCookies] unchanged. The
 * browser's `platformTransport` is built from it; an app that binds its own [HttpTransport] in cookie mode
 * wraps it the same way.
 */
public fun cookieScopedTransport(origins: Set<String>, withCookies: HttpTransport, withoutCookies: HttpTransport): HttpTransport =
    SessionCookieTransport(origins, withCookies, withoutCookies)

/**
 * The cookie scope of [stapel.network.SessionMode.HttpOnlyCookies]: a request to one of [origins] goes through
 * [withCookies] (the browser sends and stores the session cookies) and, when it is a mutation, carries the CSRF
 * header; every other request goes through [withoutCookies] unchanged.
 */
internal class SessionCookieTransport(
    origins: Set<String>,
    private val withCookies: HttpTransport,
    private val withoutCookies: HttpTransport,
) : HttpTransport {
    private val origins: Set<String> = origins.map(::normalizeOrigin).toSet()

    override suspend fun send(request: WireRequest): WireOutcome {
        if (originOf(request.url) !in origins) return withoutCookies.send(request)
        val mutation = request.method.uppercase() !in SAFE_METHODS
        val decorated = if (!mutation || request.header(CSRF_HEADER) != null) {
            request
        } else {
            WireRequest(
                request.method,
                request.url,
                request.headers + (CSRF_HEADER to CSRF_HEADER_VALUE),
                request.body,
                request.timeouts,
                request.onUpload,
            )
        }
        return withCookies.send(decorated)
    }

    override fun close() {
        withCookies.close()
        withoutCookies.close()
    }

    private companion object {
        val SAFE_METHODS = setOf("GET", "HEAD", "OPTIONS")
    }
}

/** `scheme://host[:port]` of an absolute URL, lower case, the scheme's default port dropped; null otherwise. */
internal fun originOf(url: String): String? {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd <= 0) return null
    val authority = url.substring(schemeEnd + 3).substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.isEmpty()) return null
    return normalizeOrigin(url.substring(0, schemeEnd) + "://" + authority.substringAfter('@'))
}

internal fun normalizeOrigin(origin: String): String {
    val lower = origin.trim().trimEnd('/').lowercase()
    return when {
        lower.startsWith("https://") && lower.endsWith(":443") -> lower.removeSuffix(":443")
        lower.startsWith("http://") && lower.endsWith(":80") -> lower.removeSuffix(":80")
        else -> lower
    }
}
