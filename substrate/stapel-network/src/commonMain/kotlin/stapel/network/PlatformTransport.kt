package stapel.network

import kotlin.time.Clock

/**
 * The platform [HttpTransport]: Ktor OkHttp on Android and desktop, Ktor Darwin (`NSURLSession`) on
 * iOS, Ktor Js (`fetch`) in the browser. Engine-level retries and redirects are off (every retry decision
 * belongs to the pipeline).
 *
 * Cookies: with [cookieOrigins] empty (every [SessionMode.BearerTokens] graph) no cookie is sent or stored
 * (the backend prefers a cookie over the bearer header, so a stored cookie would outrank a fresh token):
 * cookie storage is off, `Set-Cookie` is dropped and the browser fetches with `credentials: "omit"`.
 * [cookieOrigins] (the app's own API origins, `di.apiOrigins(environment)`; [SessionMode.HttpOnlyCookies]) is a
 * browser mode: requests to those origins are sent with `credentials: "include"` (the browser sends and
 * stores the session's httpOnly cookies, which the app never reads) and a mutation carries [CSRF_HEADER];
 * every other origin stays `omit`. A platform without a browser cookie jar refuses a non-empty set
 * ([IllegalArgumentException]) instead of sending requests without the session.
 *
 * @param connections how long an idle connection is kept (Android and desktop only).
 * @param clock tells the time a sleeping device spent: the pool's own timer stands still meanwhile, so without it a
 *   connection kept before the sleep passes for a recent one.
 */
public expect fun platformTransport(
    pins: CertificatePins = CertificatePins.None,
    cookieOrigins: CredentialOrigins = CredentialOrigins.None,
    connections: ConnectionPolicy = ConnectionPolicy(),
    clock: Clock? = null,
): HttpTransport

internal const val NO_COOKIE_JAR: String =
    "SessionMode.HttpOnlyCookies is a browser mode: this platform's transport keeps no cookies. Use " +
        "SessionMode.BearerTokens here, or bind an HttpTransport that keeps the session's cookies (cookieScopedTransport)."
