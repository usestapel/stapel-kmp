package stapel.audio.platform

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import stapel.audio.AudioFailure
import stapel.audio.engine.AudioFetcher
import stapel.audio.engine.FetchResult
import stapel.network.HttpTransport
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import stapel.network.WireOutcome
import stapel.network.WireRequest
import kotlin.coroutines.CoroutineContext

/**
 * Which audio hosts receive the session's bearer token: exactly [hosts] (the app's API and media hosts,
 * from the environment), compared case-insensitively, over `http`/`https` only. Every other host — a CDN,
 * a redirect target elsewhere — gets no `Authorization` header. The same rule as `ImageAuth` in
 * stapel-image-compose.
 *
 * @property authenticator the session (`stapel-session` implements it): the token, and one refresh on a 401.
 */
public class AudioAuth(
    public val authenticator: RequestAuthenticator,
    hosts: Set<String>,
) {
    /** The authenticated host names, lower-cased. */
    public val hosts: Set<String> = hosts.map { it.lowercase() }.toSet()

    init {
        require(this.hosts.none { it.isBlank() || '/' in it || ':' in it }) { "AudioAuth: hosts are bare host names, got $hosts" }
    }

    /** True when a request to [url] may carry the bearer token. */
    public fun authorizes(url: String): Boolean {
        val scheme = url.substringBefore("://", missingDelimiterValue = "").lowercase()
        if (scheme != "http" && scheme != "https") return false
        return hostOf(url) in hosts
    }

    /** Debug form (no token). */
    override fun toString(): String = "AudioAuth(hosts=$hosts)"
}

/**
 * Downloads audio URLs into [directory] once and answers the cached file afterwards (the file name is a
 * hash of the URL, the extension from the response's media type or the URL). One GET through
 * [transport] (stapel-network's wire: no cookies, no automatic redirects); the bearer token only for
 * [auth]'s hosts, one refresh and retry on a 401; up to [maxRedirects] redirects followed by hand,
 * each target judged by [auth] again. Bodies over [maxBytes] are refused. A host-relative URL (`/path`, the
 * `href` a backend renders for an attachment) is resolved against [baseUrl], the same rule as the image
 * loader's; without a [baseUrl] it fails as a network error.
 *
 * @param ioContext where files are written: `StapelDispatchers.io`.
 * @param baseUrl the app's backend (`StapelEnvironment.baseUrl`), absolute.
 */
public class HttpAudioFetcher(
    private val transport: HttpTransport,
    private val auth: AudioAuth?,
    private val directory: String,
    private val ioContext: CoroutineContext,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxRedirects: Int = 3,
    private val baseUrl: String? = null,
) : AudioFetcher {
    private val origin: String? = baseUrl?.let { base ->
        val scheme = base.substringBefore("://", missingDelimiterValue = "")
        require(scheme.isNotEmpty()) { "HttpAudioFetcher: baseUrl must be absolute, got $base" }
        "$scheme://" + base.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    }

    /** The cached file for [url], or downloads it (see the class description). */
    override suspend fun fetch(url: String): FetchResult {
        val key = cacheKey(url)
        cached(key)?.let { return FetchResult.Fetched(it) }
        var current = if (origin != null && url.startsWith("/") && !url.startsWith("//")) origin + url else url
        var redirects = 0
        while (true) {
            val response = when (val outcome = send(current)) {
                is WireOutcome.Failure -> return FetchResult.Failed(AudioFailure.Network(outcome.error))
                is WireOutcome.Response -> outcome
            }
            val location = response.header("Location")
            if (response.status in 300..399 && location != null && redirects < maxRedirects) {
                redirects++
                current = resolveLocation(current, location)
                continue
            }
            if (response.status !in 200..299) return FetchResult.Failed(AudioFailure.Http(response.status))
            if (response.body.size > maxBytes) return FetchResult.Failed(AudioFailure.TooLarge(maxBytes))
            val extension = extensionFor(response.header("Content-Type"), url)
            return store(key, extension, response.body)
        }
    }

    /** Deletes every downloaded file (call it when the session ends: downloads may be private). */
    public suspend fun clear() {
        withContext(ioContext) {
            val dir = Path(directory)
            if (SystemFileSystem.exists(dir)) SystemFileSystem.list(dir).forEach { SystemFileSystem.delete(it, mustExist = false) }
        }
    }

    private suspend fun send(url: String): WireOutcome {
        val authenticator = auth?.takeIf { it.authorizes(url) }?.authenticator
            ?: return transport.send(request(url, null))
        val token = authenticator.accessToken()
        val first = transport.send(request(url, token))
        if (first !is WireOutcome.Response || first.status != 401) return first
        val verdict = authenticator.refresh(token)
        return if (verdict is RefreshVerdict.Refreshed) transport.send(request(url, verdict.accessToken)) else first
    }

    private fun request(url: String, token: String?): WireRequest = WireRequest(
        method = "GET",
        url = url,
        headers = buildList {
            // Audio first, anything else accepted: a link route that only redirects (a backend's attachment
            // `href`) negotiates as JSON and answers 406 to `audio/*` alone.
            add("Accept" to ACCEPT)
            if (token != null) add("Authorization" to "Bearer $token")
        },
    )

    private suspend fun cached(key: String): String? = withContext(ioContext) {
        val dir = Path(directory)
        if (!SystemFileSystem.exists(dir)) return@withContext null
        SystemFileSystem.list(dir).firstOrNull { it.name.substringBefore('.') == key && !it.name.endsWith(".part") && (SystemFileSystem.metadataOrNull(it)?.size ?: 0) > 0 }?.toString()
    }

    private suspend fun store(key: String, extension: String, bytes: ByteArray): FetchResult = withContext(ioContext) {
        val dir = Path(directory)
        val target = Path(dir, "$key.$extension")
        val partial = Path(dir, "$key.$extension.part")
        try {
            SystemFileSystem.createDirectories(dir)
            SystemFileSystem.sink(partial).buffered().use { it.write(bytes) }
            SystemFileSystem.atomicMove(partial, target)
            FetchResult.Fetched(target.toString())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SystemFileSystem.delete(partial, mustExist = false)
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

/** The host of an absolute URL, lower-cased: userinfo, port, path, query and IPv6 brackets stripped. */
internal fun hostOf(url: String): String {
    val authority = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    val hostPort = authority.substringAfterLast('@')
    val host = if (hostPort.startsWith("[")) hostPort.substringBefore(']').removePrefix("[") else hostPort.substringBefore(':')
    return host.lowercase()
}

/** A redirect [location] resolved against [base]: absolute, scheme-relative or host-relative. */
internal fun resolveLocation(base: String, location: String): String {
    if ("://" in location) return location
    val scheme = base.substringBefore("://")
    if (location.startsWith("//")) return "$scheme:$location"
    val origin = scheme + "://" + base.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    if (location.startsWith("/")) return origin + location
    val dir = base.substringBefore('?').substringBefore('#').substringBeforeLast('/', missingDelimiterValue = origin)
    return "$dir/$location"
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
