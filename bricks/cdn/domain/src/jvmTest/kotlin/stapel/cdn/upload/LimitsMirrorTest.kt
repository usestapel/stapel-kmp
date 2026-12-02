package stapel.cdn.upload

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The intake mirror's defaults are copied from the pinned contract (contracts/cdn/schema.json,
 * stapel-cdn 0.31.3), which states them only in prose. This test re-reads that prose, so a re-pin that
 * moves a default fails here instead of leaving the mirror refusing what the server accepts.
 */
class LimitsMirrorTest {
    private val schema: JsonObject = Json.parseToJsonElement(File(CONTRACT).readText()).jsonObject

    private fun operation(id: String): JsonObject = schema["paths"]!!.jsonObject.values
        .flatMap { it.jsonObject.values }
        .filterIsInstance<JsonObject>()
        .single { it["operationId"]?.jsonPrimitive?.content == id }

    @Test
    fun theByteCeilingIsTheContractsMaxImageSizeDefault() {
        for (id in listOf("upload_image", "upload_avatar", "upload_typed_image")) {
            val text = operation(id)["description"]!!.jsonPrimitive.content
            val mb = assertNotNull(Regex("""MAX_IMAGE_SIZE\\?"\\?\]`, (\d+)MB by default""").find(text), "$id names MAX_IMAGE_SIZE").groupValues[1]
            assertEquals(IntakeLimits.MAX_IMAGE_BYTES, mb.toLong() * 1024 * 1024, id)
        }
    }

    @Test
    fun theExtensionsAreTheContractsImageList() {
        val request = schema["components"]!!.jsonObject["schemas"]!!.jsonObject["ImageUploadRequest"]!!.jsonObject
        val text = request["properties"]!!.jsonObject["file"]!!.jsonObject["description"]!!.jsonPrimitive.content
        val list = assertNotNull(Regex("""Images: ([a-z, ]+)\.""").find(text)).groupValues[1]
        assertEquals(list.split(",").map { "." + it.trim() }.toSet(), IntakeLimits.IMAGE_EXTENSIONS)
    }

    private companion object {
        /** Gradle runs tests in the module directory (bricks/cdn/domain). */
        const val CONTRACT = "../../../contracts/cdn/schema.json"
    }
}
