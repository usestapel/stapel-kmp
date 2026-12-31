@file:OptIn(stapel.result.InternalStapelApi::class)

package stapel.audio.platform

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import stapel.audio.AudioFailure
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.audio.engine.AudioFetcher
import stapel.audio.engine.FetchResult
import stapel.config.urlForMessage
import stapel.network.CredentialOrigins
import stapel.network.CredentialTarget
import stapel.network.HttpTransport
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.SessionCredential
import stapel.network.WireOutcome
import stapel.network.WireRequest
import stapel.network.resolveUrl
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext

/**
 * Which audio URLs receive the session's bearer token: those of [origins] (`apiOrigins(environment)`; scheme, host
 * and port), over `http`/`https`. Any other URL (a CDN, a redirect target elsewhere) is fetched without
 * credentials. The same rule as `ImageAuth` in stapel-image-compose.
 *
 * @property authenticator the session (`stapel-session` implements it): the token, and one refresh on a 401.
 * @property origins where the token may go.
 */
public class AudioAuth(
    public val authenticator: RequestAuthenticator,
    public val origins: CredentialOrigins,
) {
    /** True when a request to [url] may carry the bearer token. */
    public fun authorizes(url: String): Boolean = target(url) != null

    internal fun target(url: String): CredentialTarget? = origins.target(url)?.takeIf { !it.isSocket }

    /** Debug form (no token). */
    override fun toString(): String = "AudioAuth($origins)"
}

/**
 * Downloads audio URLs into [storage] once and answers the cached item afterwards (the name is a hash of
 * the URL, the extension from the response's media type or the URL). One GET through
 * [transport] (stapel-network's wire: no cookies, no automatic redirects); the bearer token only for
 * [auth]'s origins, one refresh and retry on a 401; up to [maxRedirects] redirects followed by hand: the token
 * goes along while every hop stays on the first URL's origin, and never again once one left it. In a browser
 * `fetch` follows them instead, because a page cannot read a redirect. Bodies over [maxBytes] are refused. A host-relative URL (`/path`, the
 * `href` a backend renders for an attachment) is resolved against [baseUrl], the same rule as the image
 * loader's; without a [baseUrl] it fails as a network error.
 *
 * [clear] deletes the downloads; `audioModule()` calls it whenever a session ends. One still under way then is not kept.
 *
 * @param storage the download cache (Android `cacheDir/stapel-audio`, iOS `Library/Caches/stapel-audio`,
 *   the desktop's temporary directory, a browser's origin-private file system).
 * @param ioContext where the storage is written: `StapelDispatchers.io`.
 * @param baseUrl the app's backend (`StapelEnvironment.baseUrl`), absolute.
 */
public class HttpAudioFetcher(
    private val transport: HttpTransport,
    private val auth: AudioAuth?,
    private val storage: AudioStorage,
    private val ioContext: CoroutineContext,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxRedirects: Int = 3,
    private val baseUrl: String? = null,
) : AudioFetcher {
    init {
        require(baseUrl == null || resolveUrl(baseUrl, "/") != null) { "HttpAudioFetcher: baseUrl must be absolute, got ${urlForMessage(baseUrl.orEmpty())}" }
    }

    @Volatile
    private var clears = 0

    /** The last [clear] left something, or the storage did not say. */
    @Volatile
    private var uncleared = false

    /** The cached item for [url], or downloads it (see the class description). */
    override suspend fun fetch(url: String): FetchResult {
        val key = cacheKey(url)
        val before = clears
        cached(key)?.let { return FetchResult.Fetched(it) }
        var current = if (baseUrl != null && url.startsWith("/") && !url.startsWith("//")) resolveUrl(baseUrl, url) ?: url else url
        var target = auth?.target(current)
        var redirects = 0
        while (true) {
            val response = when (val outcome = send(current, target)) {
                is WireOutcome.Failure -> return FetchResult.Failed(AudioFailure.Network(outcome.error))
                is WireOutcome.Response -> outcome
            }
            val location = response.header("Location")
            if (response.status in 300..399 && location != null && redirects < maxRedirects) {
                redirects++
                target = target?.redirectedTo(location)
                current = resolveUrl(current, location) ?: return FetchResult.Failed(AudioFailure.Http(response.status))
                continue
            }
            if (response.status !in 200..299) return FetchResult.Failed(AudioFailure.Http(response.status))
            if (response.body.size > maxBytes) return FetchResult.Failed(AudioFailure.TooLarge(maxBytes))
            val extension = extensionFor(response.header("Content-Type"), url)
            return store(key, extension, response.body, before)
        }
    }

    /** Deletes every download (call it when the session ends: downloads may be private); what is left is deleted before the next [fetch]. */
    public suspend fun clear() {
        clears++
        uncleared = true
        withContext(ioContext) {
            storage.clear()
            uncleared = storage.items()?.isEmpty() != true
        }
    }

    /** One GET: with the session's token to [target], or without credentials to [url] when there is none. */
    private suspend fun send(url: String, target: CredentialTarget?): WireOutcome {
        val authenticator = auth?.authenticator
        if (authenticator == null || target == null) return transport.send(request(url, null))
        val asked = authenticator.caller()
        val credential = authenticator.credential()
        // The browser would fetch it with the next person's cookies. After a plain sign-out it goes on as nobody's.
        if (asked != null && credential?.session != asked.session && (credential != null || authenticator.isSucceeded(asked))) return WireOutcome.Response(401, emptyList(), ByteArray(0))
        val token = (credential as? SessionCredential.Bearer)?.token
        val first = transport.send(request(target.url, token?.let(target::authorization)))
        if (first !is WireOutcome.Response || first.status != 401) return first
        // Bound to the session the first request went out under: another account's session never retries it.
        val verdict = if (credential != null) authenticator.refresh(credential) else authenticator.refresh(token)
        if (verdict !is RefreshVerdict.Refreshed) return first
        // Renewed cookies go by themselves: only a bearer is a token to send.
        val renewed = when (credential) {
            is SessionCredential.Bearer -> verdict.accessToken
            is SessionCredential.Cookies -> null
            null -> (authenticator.credential() as? SessionCredential.Bearer)?.token
        }
        return transport.send(request(target.url, renewed?.let(target::authorization)))
    }

    private fun request(url: String, authorization: Pair<String, String>?): WireRequest = WireRequest(
        method = "GET",
        url = url,
        headers = buildList {
            // Audio first, anything else accepted: a link route that only redirects (a backend's attachment
            // `href`) negotiates as JSON and answers 406 to `audio/*` alone.
            add("Accept" to ACCEPT)
            authorization?.let(::add)
        },
        browserFollowsRedirects = true,
    )

    private suspend fun cached(key: String): AudioHandle? = withContext(ioContext) {
        if (uncleared) {
            storage.clear()
            // A storage that cannot list is told once more, not at every download.
            uncleared = storage.items()?.isNotEmpty() == true
            if (uncleared) return@withContext null
        }
        for (extension in CACHE_EXTENSIONS) {
            val handle = storage.create("$key.$extension")
            if (storage.length(handle) > 0) return@withContext storage.located(handle)
        }
        null
    }

    private suspend fun store(key: String, extension: String, bytes: ByteArray, before: Int): FetchResult = withContext(ioContext) {
        try {
            val handle = storage.create("$key.$extension")
            val place = if (storage.write(handle, bytes)) storage.located(handle) else null
            if (clears != before) {
                storage.delete(handle)
                return@withContext FetchResult.Failed(AudioFailure.Http(401))
            }
            if (place != null) FetchResult.Fetched(place) else FetchResult.Failed(AudioFailure.Io("cannot store ${handle.id}"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FetchResult.Failed(AudioFailure.Io(e.message ?: e.toString()))
        }
    }

    /** Holder of the default limit. */
    public companion object {
        /** 25 MiB: about 30 minutes of 96 kbps AAC. */
        public const val DEFAULT_MAX_BYTES: Long = 25L * 1024 * 1024

        private const val ACCEPT = "audio/*, */*;q=0.1"
    }
}

/** A 64-bit FNV-1a hash of [url] in hex: the cache file name. */
internal fun cacheKey(url: String): String {
    var hash = -0x340d631b7bdddcdbL
    for (byte in url.encodeToByteArray()) {
        hash = hash xor (byte.toLong() and 0xff)
        hash *= 0x100000001b3L
    }
    return hash.toULong().toString(16).padStart(16, '0')
}

/** The file extension for a downloaded body: from its media type, else the URL's, else `bin`. */
internal fun extensionFor(contentType: String?, url: String): String {
    when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
        "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/mp4a-latm" -> return "m4a"
        "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave" -> return "wav"
        "audio/mpeg", "audio/mp3" -> return "mp3"
        "audio/ogg", "audio/opus" -> return "ogg"
        "audio/webm" -> return "webm"
    }
    val fromUrl = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()
    return if (fromUrl in KNOWN_EXTENSIONS) fromUrl else "bin"
}

private val KNOWN_EXTENSIONS = setOf("m4a", "mp4", "aac", "wav", "mp3", "ogg", "oga", "opus", "webm")

/** Every extension [extensionFor] can answer: where a cached download is looked for. */
private val CACHE_EXTENSIONS = listOf("m4a", "wav", "mp3", "ogg", "webm", "mp4", "aac", "oga", "opus", "bin")
