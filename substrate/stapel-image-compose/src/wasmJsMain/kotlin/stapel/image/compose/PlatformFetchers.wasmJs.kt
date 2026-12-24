package stapel.image.compose

import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import kotlinx.coroutines.await
import okio.Buffer
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import kotlin.js.Promise

// A picked file's preview is a blob: URL of the page (stapel-ui's BrowserImagePicker); Coil's network fetcher
// takes http(s) only.
internal actual fun platformFetchers(): List<Fetcher.Factory<Uri>> = listOf(BlobFetcher.Factory)

/** Reads a `blob:` URL of this page through `fetch` (no network, no credentials: the bytes are the page's). */
internal class BlobFetcher(private val url: String, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val blob = readBlob(url).await<JsAny>()
        val bytes = blobBytes(blob).toByteArray()
        return SourceFetchResult(
            source = ImageSource(Buffer().write(bytes), options.fileSystem),
            mimeType = blobType(blob).ifEmpty { null },
            dataSource = DataSource.MEMORY,
        )
    }

    /** Takes `blob:` URIs only (by prefix: Coil's `Uri.scheme` is not `blob` for `blob:http://…`, measured). */
    object Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            data.toString().let { if (it.startsWith("blob:")) BlobFetcher(it, options) else null }
    }
}

@JsFun(
    """(url) => fetch(url).then((r) => r.arrayBuffer().then((b) => ({ bytes: new Int8Array(b),
        type: r.headers.get('content-type') || '' })))""",
)
private external fun readBlob(url: String): Promise<JsAny>

@JsFun("(b) => b.bytes")
private external fun blobBytes(blob: JsAny): Int8Array

@JsFun("(b) => b.type")
private external fun blobType(blob: JsAny): String

internal actual fun coilContext(platform: stapel.runtime.PlatformContext): coil3.PlatformContext = coil3.PlatformContext.INSTANCE

// No disk cache in the browser.
internal actual fun ImageLoader.Builder.appDiskCache(appId: String) {}
