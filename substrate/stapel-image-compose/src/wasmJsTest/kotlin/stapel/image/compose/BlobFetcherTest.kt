package stapel.image.compose

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.toUri
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A picked file's `blob:` preview is read by the loader's own fetcher in the page. */
class BlobFetcherTest {
    private val options = Options(PlatformContext.INSTANCE)
    private val loader = ImageLoader.Builder(PlatformContext.INSTANCE).build()

    @Test
    fun aBlobUrlIsReadWithItsType() = runTest {
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 4, 5, 6)
        val url = blobUrl(bytes.joinToString(",") { it.toString() }, "image/png")
        val fetcher = assertNotNull(BlobFetcher.Factory.create(url.toUri(), options, loader))
        val result = assertIs<SourceFetchResult>(fetcher.fetch())
        assertEquals("image/png", result.mimeType)
        assertContentEquals(bytes, result.source.source().readByteArray())
    }

    @Test
    fun otherSchemesAreLeftToTheNetworkFetcher() {
        assertNull(BlobFetcher.Factory.create("https://example.test/a.png".toUri(), options, loader))
        assertEquals(listOf<Any>(BlobFetcher.Factory), platformFetchers())
    }
}

@JsFun("(csv, type) => URL.createObjectURL(new Blob([new Int8Array(csv.split(',').map(Number))], { type: type }))")
private external fun blobUrl(csv: String, type: String): String
