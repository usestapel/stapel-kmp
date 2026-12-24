package stapel.image.compose

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.test.runTest
import stapel.network.CredentialOrigins
import stapel.network.RefreshVerdict
import stapel.network.RequestAuthenticator
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

private val PICTURE = Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")

private object SignedIn : RequestAuthenticator {
    override suspend fun accessToken(): String = "token"
    override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Refreshed("token")
}

/** The real loader with a disk cache against a loopback server: only a picture is ever stored. */
class ErrorResponsesAreNotCachedTest {
    /** A server that answers [first] once and the picture from then on. */
    private suspend fun withServer(first: HttpStatusCode, block: suspend (url: String, hits: () -> Int) -> Unit) {
        var hits = 0
        val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            routing {
                get("/img.png") {
                    if (hits++ == 0) call.respondText("missing", status = first)
                    else call.respondBytes(PICTURE, ContentType.Image.PNG)
                }
            }
        }
        server.startSuspend(wait = false)
        try {
            val port = server.engine.resolvedConnectors().first().port
            block("http://127.0.0.1:$port/img.png") { hits }
        } finally {
            server.stopSuspend(gracePeriodMillis = 0, timeoutMillis = 500)
        }
    }

    private fun loader(cache: DiskCache, auth: ImageAuth? = null) =
        stapelImageLoader(PlatformContext.INSTANCE, testHttpClient(), auth) {
            memoryCachePolicy(CachePolicy.DISABLED)
            diskCache(cache)
        }

    private suspend fun ImageLoader.get(url: String) = execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(url).build())

    private suspend fun askedAgainAfter(status: HttpStatusCode, url: String, hits: () -> Int, images: ImageLoader) {
        assertIs<ErrorResult>(images.get(url), "$engineName: $status")
        assertIs<SuccessResult>(images.get(url), "$engineName: the $status was stored")
        assertIs<SuccessResult>(images.get(url))
        assertEquals(2, hits(), "$engineName: the picture itself is served from disk")
    }

    @Test
    fun aMissingPictureIsAskedForAgain() = runTest(timeout = 60.seconds) {
        for (status in listOf(HttpStatusCode.NotFound, HttpStatusCode.Gone, HttpStatusCode.InternalServerError)) {
            withServer(status) { url, hits -> withTempDiskCache { askedAgainAfter(status, url, hits, loader(it)) } }
        }
    }

    @Test
    fun theAuthenticatedClientStoresNoErrorEither() = runTest(timeout = 60.seconds) {
        withServer(HttpStatusCode.NotFound) { url, hits ->
            val auth = ImageAuth(SignedIn, CredentialOrigins(setOf(url.removeSuffix("/img.png")), allowCleartext = true))
            withTempDiskCache { askedAgainAfter(HttpStatusCode.NotFound, url, hits, loader(it, auth)) }
        }
    }

    /** Coil's own fetcher stores a 404; a cache that holds one must not keep the picture missing. */
    @OptIn(coil3.annotation.ExperimentalCoilApi::class)
    @Test
    fun anErrorAlreadyOnDiskIsAskedForAgain() = runTest(timeout = 60.seconds) {
        withServer(HttpStatusCode.NotFound) { url, hits ->
            withTempDiskCache { cache ->
                val plain = ImageLoader.Builder(PlatformContext.INSTANCE)
                    .components { add(KtorNetworkFetcherFactory(testHttpClient())) }
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCache(cache)
                    .build()
                assertIs<ErrorResult>(plain.get(url))
                assertIs<ErrorResult>(plain.get(url))
                assertEquals(1, hits(), "the harness sees a stored 404")

                assertIs<SuccessResult>(loader(cache).get(url))
                assertEquals(2, hits())
            }
        }
    }
}
