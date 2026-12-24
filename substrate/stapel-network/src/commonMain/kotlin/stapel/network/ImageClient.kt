package stapel.network

import io.ktor.client.HttpClient

/**
 * A Ktor client for loading pictures (an image loader's fetcher): the engine of [platformTransport] with the same
 * certificate [pins], and no session of its own: no authenticator, no `Authorization` header, no cookie store.
 * What an image request may carry is decided per URL by its caller (`stapel-image-compose`'s `ImageAuth`).
 * Redirects are followed, as a picture URL needs; a caller that adds a credential turns them off on a copy
 * (`config { followRedirects = false }`). The caller closes it.
 *
 * With `networkModule()` it is bound under `di.NetworkQualifiers.Images`.
 *
 * @param pins certificate pins; a browser refuses a non-empty set, as [platformTransport] does.
 * @param sameOriginCookies browser only, for [SessionMode.HttpOnlyCookies]: `fetch` keeps its default
 *   `credentials: "same-origin"`, so pictures of the page's own origin get the session cookie; another origin
 *   gets none. Off (default), the browser sends no cookie at all. Ignored on other platforms.
 */
public expect fun platformImageClient(
    pins: CertificatePins = CertificatePins.None,
    sameOriginCookies: Boolean = false,
): HttpClient
