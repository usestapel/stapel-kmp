package stapel.image.compose

import coil3.Extras
import coil3.Uri
import coil3.fetch.Fetcher
import coil3.intercept.Interceptor
import coil3.network.HttpException
import coil3.network.NetworkHeaders
import coil3.network.NetworkResponse
import coil3.network.httpHeaders
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.Options
import stapel.network.CredentialOrigins
import stapel.network.CredentialTarget
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCredential
import stapel.network.isCredentialHeader

/**
 * Which image URLs receive the session's bearer token: those of [origins] (`apiOrigins(environment)`; scheme, host
 * and port), over `http`/`https`. Every other URL, a CDN or an external link, is fetched without credentials,
 * whatever headers the request carried.
 *
 * @property authenticator the session (`stapel-session` implements it): the token, and one refresh on a 401.
 * @property origins where the token may go.
 */
public class ImageAuth(
    public val authenticator: RequestAuthenticator,
    public val origins: CredentialOrigins,
) {
    /** True when a request to [url] may carry the bearer token. */
    public fun authorizes(url: String): Boolean = target(url) != null

    internal fun target(url: String): CredentialTarget? = origins.target(url)?.takeIf { !it.isSocket }

    /** Debug form (no token). */
    override fun toString(): String = "ImageAuth($origins)"
}

/** Adds the bearer token to requests within [auth]'s origins, strips the credential headers from every other one, refreshes once on a 401. */
internal class BearerInterceptor(private val auth: ImageAuth) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val target = auth.target(request.data.toString())
            ?: return chain.withRequest(request.withoutCredentials()).proceed()
        val asked = auth.authenticator.caller()
        val credential = auth.authenticator.credential()
        if (asked != null && credential?.session != asked.session && (credential != null || auth.authenticator.isSucceeded(asked))) {
            // The browser would fetch it with the next person's cookies. After a plain sign-out it goes on as nobody's.
            return ErrorResult(image = null, request = request, throwable = HttpException(NetworkResponse(code = 401)))
        }
        val token = (credential as? SessionCredential.Bearer)?.token
            ?: return chain.withRequest(request.withoutCredentials()).proceed()
        val result = chain.withRequest(request.withBearer(target, token)).proceed()
        val status = ((result as? ErrorResult)?.throwable as? HttpException)?.response?.code
        if (status != 401) return result
        // Bound to the session the first request went out under: another account's session never retries it.
        return when (val verdict = auth.authenticator.refresh(credential)) {
            is RefreshVerdict.Refreshed -> chain.withRequest(request.withBearer(target, verdict.accessToken)).proceed()
            else -> result
        }
    }

    private fun ImageRequest.withBearer(target: CredentialTarget, token: String): ImageRequest {
        val (name, value) = target.authorization(token)
        return newBuilder().data(target.url).httpHeaders(httpHeaders.newBuilder().set(name, value).build()).build()
    }

    private fun ImageRequest.withoutCredentials(): ImageRequest =
        httpHeaders.withoutCredentials()?.let { newBuilder().httpHeaders(it).build() } ?: this
}

/** These headers without the credential ones; null when there is none to take off. */
private fun NetworkHeaders.withoutCredentials(): NetworkHeaders? {
    val headers = asMap()
    if (headers.keys.none(::isCredentialHeader)) return null
    val kept = NetworkHeaders.Builder()
    headers.filterKeys { !isCredentialHeader(it) }.forEach { (name, values) -> kept.set(name, values) }
    return kept.build()
}

/**
 * Picks the HTTP client by origin: requests within [auth]'s origins go through [authenticated] (redirects off, so
 * a redirect never carries the token elsewhere), every other request through [bare], without credential headers:
 * the URL fetched is judged here again, after every interceptor and mapper.
 */
internal class OriginRoutedFetcherFactory(
    private val auth: ImageAuth,
    private val authenticated: Fetcher.Factory<Uri>,
    private val bare: Fetcher.Factory<Uri>,
) : Fetcher.Factory<Uri> {
    override fun create(data: Uri, options: Options, imageLoader: coil3.ImageLoader): Fetcher? {
        if (auth.authorizes(data.toString())) return authenticated.create(data, options, imageLoader)
        val kept = options.httpHeaders.withoutCredentials() ?: return bare.create(data, options, imageLoader)
        val extras = options.extras.newBuilder().set(Extras.Key.httpHeaders, kept).build()
        return bare.create(data, options.copy(extras = extras), imageLoader)
    }
}
