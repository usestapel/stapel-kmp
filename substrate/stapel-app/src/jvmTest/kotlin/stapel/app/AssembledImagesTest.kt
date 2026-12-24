package stapel.app

import coil3.ImageLoader
import coil3.PlatformContext as CoilPlatformContext
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.request.ImageRequest
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import org.koin.dsl.module
import stapel.app.di.stapelApp
import stapel.image.compose.CoilStapelImages
import stapel.image.compose.di.stapelImagesModule
import stapel.network.di.NetworkQualifiers
import stapel.runtime.PlatformContext
import stapel.testing.testEnvironment
import stapel.ui.StapelImages
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** `stapelApp { modules(stapelImagesModule()) }` is the whole image wiring of an app. */
class AssembledImagesTest {
    private val cacheDir = createTempDirectory("stapel-images").toFile()

    @AfterTest
    fun deleteTheCache() {
        cacheDir.deleteRecursively()
    }

    private fun app(images: Boolean, override: org.koin.core.module.Module? = null) = stapelApp(PlatformContext()) {
        environment(testEnvironment())
        withoutSessions()
        if (images) modules(stapelImagesModule { diskCache { DiskCache.Builder().directory(cacheDir).build() } })
        if (override != null) overrides(override)
        global(false)
    }

    @Test
    fun theLoaderAndItsClientResolveOnceTheModuleIsInstalled() {
        app(images = true).use { app ->
            assertNotNull(app.koin.get<HttpClient>(NetworkQualifiers.Images))
            assertNotNull(app.koin.get<ImageLoader>())
            assertIs<CoilStapelImages>(app.koin.get<StapelImages>())
        }
        app(images = false).use { app ->
            assertNull(app.koin.getOrNull<ImageLoader>())
            assertNull(app.koin.getOrNull<StapelImages>())
        }
    }

    @Test
    fun theLoaderFetchesThroughTheNetworkModulesImageClientFromTheAppsBackend() = runTest {
        val asked = mutableListOf<String>()
        val client = HttpClient(
            MockEngine { request ->
                asked += request.url.toString()
                respondError(HttpStatusCode.NotFound)
            },
        )
        app(images = true, override = module { single<HttpClient>(NetworkQualifiers.Images) { client } }).use { app ->
            app.koin.get<ImageLoader>().execute(ImageRequest.Builder(CoilPlatformContext.INSTANCE).data("/avatar/a/120.webp").build())
            val base = testEnvironment().endpoint("cdn").baseUrl.trimEnd('/')
            assertEquals(listOf("$base/avatar/a/120.webp"), asked)
        }
    }
}
