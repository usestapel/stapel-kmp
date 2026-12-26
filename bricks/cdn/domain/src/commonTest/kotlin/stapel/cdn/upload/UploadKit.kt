package stapel.cdn.upload

import kotlinx.coroutines.CompletableDeferred
import kotlinx.io.Buffer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import stapel.cdn.api.CdnApi
import stapel.cdn.api.CdnContractExamples
import stapel.cdn.api.error.CheckFileExistsGetError
import stapel.cdn.api.error.UploadImageError
import stapel.cdn.api.model.FileExistsResponse
import stapel.cdn.api.model.ImageUploadResponse
import stapel.cdn.api.model.Type
import stapel.cdn.api.model.VariantsStatus
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.ImageTranscoder
import stapel.image.OutputFormat
import stapel.image.PixelSize
import stapel.image.PrepareOutcome
import stapel.image.PreparedImage
import stapel.result.StapelResult
import stapel.wire.FilePart
import stapel.wire.WireJson

/** Fixtures shared by the upload tests: contract example rows, a counting transcoder, a gated API. */
object UploadKit {
    /** The contract's own example of [operationId] / [label], decoded. */
    @Suppress("UNCHECKED_CAST")
    fun <T> example(operationId: String, label: String): T {
        val e = CdnContractExamples.all.single { it.operationId == operationId && it.label == label }
        return WireJson.decodeFromString(e.serializer as KSerializer<Any>, e.json) as T
    }

    /** The contract's upload answer, stored as [assetType] with [status], under [hash]. */
    fun uploaded(assetType: String = "product", status: VariantsStatus = VariantsStatus.Ready, hash: String = HASH): ImageUploadResponse {
        val base: ImageUploadResponse = example("upload_image", "response 201 ImageUploaded")
        return base.copy(image = base.image.copy(prefix = "$assetType/$hash", type = Type.of(assetType), variantsStatus = status, fileHash = hash))
    }

    /** A `file/exists/` answer: an image row of [assetType] with [status]. */
    fun found(assetType: String, status: String = "ready", hash: String = HASH, kind: String = "image"): FileExistsResponse =
        FileExistsResponse(
            file = buildJsonObject {
                put("type", assetType)
                put("prefix", "$assetType/$hash")
                put("file_hash", hash)
                put("variants_status", status)
            },
            exists = true,
            type = kind,
        )

    val notFound: FileExistsResponse = FileExistsResponse(file = null, exists = false, type = null)

    const val HASH: String = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"

    fun source(size: Long? = 3_000_000, name: String = "IMG_0001.HEIC", bytes: ByteArray = ByteArray(16) { it.toByte() }): ImageSource =
        ImageSource(name, "image/heic", size) { Buffer().apply { write(bytes) } }

    fun file(bytes: ByteArray = ByteArray(16) { it.toByte() }): FilePart =
        FilePart("a.jpg", "image/jpeg", bytes.size.toLong()) { Buffer().apply { write(bytes) } }
}

/** A transcoder that re-encodes to [bytes] named [name], counting prepares and opens of its output. */
class CountingTranscoder(
    private val bytes: ByteArray = "prepared".encodeToByteArray(),
    private val name: String = "IMG_0001.jpg",
    private val size: Long? = bytes.size.toLong(),
    private val failure: Exception? = null,
) : ImageTranscoder {
    var prepares: Int = 0
    var opens: Int = 0

    override suspend fun prepare(source: ImageSource, policy: DownscalePolicy): PreparedImage {
        prepares++
        failure?.let { throw it }
        return PreparedImage(name, "image/jpeg", size, PrepareOutcome.Reencoded(PixelSize(4000, 3000), PixelSize(1440, 1080), OutputFormat.Jpeg)) {
            opens++
            Buffer().apply { write(bytes) }
        }
    }
}

/** [delegate] with `upload_image` (and, when [holdChecks], `check_file_exists_get`) held at a gate until [release]. */
class GatedApi(private val delegate: CdnApi, private val holdChecks: Boolean = false) : CdnApi by delegate {
    var started: Int = 0
    var checks: Int = 0
    private var gate = CompletableDeferred<Unit>()

    override suspend fun checkFileExistsGet(fileHash: String): StapelResult<FileExistsResponse, CheckFileExistsGetError> {
        checks++
        if (holdChecks) gate.await()
        return delegate.checkFileExistsGet(fileHash)
    }

    fun release() {
        gate.complete(Unit)
    }

    fun close() {
        gate = CompletableDeferred()
    }

    override suspend fun uploadImage(
        `file`: FilePart,
        type: String?,
        onProgress: ((sent: Long, total: Long?) -> Unit)?,
    ): StapelResult<ImageUploadResponse, UploadImageError> {
        started++
        gate.await()
        return delegate.uploadImage(file, type, onProgress)
    }
}
