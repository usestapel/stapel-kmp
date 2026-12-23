package stapel.network

import io.ktor.http.parseUrl
import stapel.config.isLocalHost

/**
 * The origins (scheme + host + port) that receive this session's credentials: the bearer token, the session
 * cookies with their CSRF header, and the workspace header. The one decision every request of the SDK goes
 * through: [target] answers for one URL, and a credential header is built only by the [CredentialTarget] it
 * returns. `di.apiOrigins(environment)` is the default set (the environment's own endpoints); a media or
 * realtime host the backend serves elsewhere is added by naming its origin.
 *
 * Scheme, host and port are compared exactly: the host without regard to letter case, a missing port as the
 * scheme's default, `wss` as `https` and `ws` as `http`. There is no wildcard, suffix or prefix.
 *
 * @param origins `scheme://host[:port]`, `http` or `https`; an internationalised host in its `xn--` form.
 * @param allowCleartext admits `http://` origins, on local hosts only (`isLocalHost`): local development.
 *   Without it an `http://` origin is refused.
 * @throws IllegalArgumentException for an entry that is not an origin, or a cleartext one not admitted.
 */
public class CredentialOrigins(origins: Set<String>, allowCleartext: Boolean = false) {
    private val allowed: Set<Origin> = origins.mapTo(LinkedHashSet()) { entry ->
        val url = WebUrl.parse(entry)
        require(url != null && !url.isSocket && (url.rest.isEmpty() || url.rest == "/")) {
            "CredentialOrigins: '$entry' is not an origin (http(s)://host[:port], an internationalised host as xn--)"
        }
        require(url.origin.secure || (allowCleartext && isLocalHost(url.origin.host))) {
            "CredentialOrigins: '$entry' is cleartext; credentials go over http only to a local host with allowCleartext = true"
        }
        url.origin
    }

    /** True when no URL receives credentials. */
    public val isEmpty: Boolean get() = allowed.isEmpty()

    /**
     * [url] as a request that may carry the session's credentials, or null when it may not: another origin, a
     * relative URL (resolve it with [resolveUrl] first), or an address that parsers read differently (userinfo,
     * a backslash, a control character, a host with a trailing dot, percent escapes or non-ASCII letters).
     */
    public fun target(url: String): CredentialTarget? =
        WebUrl.parse(url)?.takeIf { it.origin in allowed }?.let(::CredentialTarget)

    /** The origins. */
    override fun toString(): String = "CredentialOrigins(${allowed.joinToString()})"

    /** Holder of [None]. */
    public companion object {
        /** No URL receives credentials. */
        public val None: CredentialOrigins = CredentialOrigins(emptySet())
    }
}

/**
 * A URL that [CredentialOrigins.target] admitted, and the only source of credential headers. Send exactly
 * [url]: it is the address that was judged.
 */
public class CredentialTarget internal constructor(private val parsed: WebUrl) {
    /** The absolute URL, scheme and host in lower case, a default port dropped. */
    public val url: String get() = parsed.text

    /** True for `ws` / `wss`. */
    public val isSocket: Boolean get() = parsed.isSocket

    /** The `Authorization: Bearer` header line for [token]. */
    public fun authorization(token: String): Pair<String, String> = AUTHORIZATION to "Bearer $token"

    /** The CSRF header line of a cookie-authenticated mutation. */
    internal fun csrf(): Pair<String, String> = CSRF_HEADER to CSRF_HEADER_VALUE

    /**
     * Where a redirect from here to [location] may still carry the credentials: the same origin only, whatever
     * other origins are allowed; null otherwise. A chain that got null stays without credentials to its end.
     */
    public fun redirectedTo(location: String): CredentialTarget? =
        resolveUrl(url, location)?.let(WebUrl::parse)?.takeIf { it.origin == parsed.origin }?.let(::CredentialTarget)

    /** The URL. */
    override fun toString(): String = url
}

/**
 * [reference] against the absolute [base], as a redirect's `Location` or a backend's host-relative link is
 * read: an absolute URL as it is, `//host/path` with the base's scheme, `/path` on the base's origin, anything
 * else beside the base's last path segment. Null when [base] is not an absolute http(s) or ws(s) URL.
 */
public fun resolveUrl(base: String, reference: String): String? {
    if (ABSOLUTE.containsMatchIn(reference)) return reference
    val from = WebUrl.parse(base) ?: return null
    if (reference.startsWith("//")) return "${from.scheme}:$reference"
    val origin = from.text.removeSuffix(from.rest)
    if (reference.startsWith("/")) return origin + reference
    val path = from.rest.substringBefore('#').substringBefore('?')
    if (reference.startsWith("?")) return origin + path + reference
    return origin + path.substringBeforeLast('/', missingDelimiterValue = "") + "/" + reference
}

/** True for a header that carries or accompanies a session credential; a request to another origin sends none. */
public fun isCredentialHeader(name: String): Boolean = name.lowercase() in CREDENTIAL_HEADERS

/** The headers only the pipeline (the bearer) and the platform transport (cookies) may set. */
internal fun isSessionHeader(name: String): Boolean =
    name.equals(AUTHORIZATION, ignoreCase = true) || name.equals(COOKIE, ignoreCase = true)

/** `X-Requested-With`: the header a cookie-authenticated mutation carries (the backend's CSRF rule). */
public const val CSRF_HEADER: String = "X-Requested-With"

/** The value of [CSRF_HEADER]. */
public const val CSRF_HEADER_VALUE: String = "XMLHttpRequest"

internal const val WORKSPACE_HEADER: String = "X-Workspace-Id"

private const val AUTHORIZATION = "Authorization"

private const val COOKIE = "Cookie"

private val CREDENTIAL_HEADERS: Set<String> =
    setOf(AUTHORIZATION, "Proxy-Authorization", COOKIE, CSRF_HEADER, WORKSPACE_HEADER).map { it.lowercase() }.toSet()

private val ABSOLUTE = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

/** What is compared: TLS or not, the lower-case host, the effective port. */
internal data class Origin(val secure: Boolean, val host: String, val port: Int) {
    override fun toString(): String = "${if (secure) "https" else "http"}://$host" + if (port == defaultPort(secure)) "" else ":$port"
}

private fun defaultPort(secure: Boolean): Int = if (secure) 443 else 80

/**
 * An absolute http(s) / ws(s) URL whose authority every URL parser in use reads the same way. The grammar is
 * narrower than theirs on purpose: what they disagree on is not parsed. [rest] is the path, query and fragment
 * as given.
 */
internal class WebUrl private constructor(val scheme: String, val origin: Origin, val rest: String) {
    val isSocket: Boolean get() = scheme.startsWith("ws")

    val text: String get() = "$scheme://" + origin.toString().substringAfter("://") + rest

    companion object {
        private val SECURE = mapOf("https" to true, "wss" to true, "http" to false, "ws" to false)
        private val HOST = Regex("[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*|\\[[0-9A-Fa-f:.]+]")
        private val PORT = Regex("[1-9][0-9]{0,4}")

        fun parse(url: String): WebUrl? {
            if (url.any { it < ' ' || it == '\u007F' || it == '\\' }) return null
            val schemeEnd = url.indexOf("://")
            if (schemeEnd <= 0) return null
            // The map lookup admits ASCII only; the host is checked before it is lower-cased, since some
            // non-ASCII letters lower-case to ASCII ones.
            val scheme = url.substring(0, schemeEnd).takeIf { s -> s.all { it < '\u0080' } }?.lowercase() ?: return null
            val secure = SECURE[scheme] ?: return null
            val start = schemeEnd + 3
            val end = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
            val authority = url.substring(start, end)
            val portMark = authority.indexOf(':', startIndex = authority.lastIndexOf(']') + 1)
            val host = if (portMark < 0) authority else authority.substring(0, portMark)
            if (!HOST.matches(host)) return null
            val port = when {
                portMark < 0 -> defaultPort(secure)
                else -> authority.substring(portMark + 1).takeIf(PORT::matches)?.toInt()?.takeIf { it <= 0xFFFF } ?: return null
            }
            val parsed = WebUrl(scheme, Origin(secure, host.lowercase(), port), url.substring(end))
            // The client parses the URL again before it connects: both readings must agree.
            val client = parseUrl(parsed.text) ?: return null
            val agrees = client.protocol.name == scheme && client.host.equals(parsed.origin.host, ignoreCase = true) &&
                client.port == port && client.user == null && client.password == null
            return parsed.takeIf { agrees }
        }
    }
}
