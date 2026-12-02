package stapel.image.edit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.image.PixelSize

/** Reading the vector files the way a port would: plain JSON values. */
internal object VectorJson {
    fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    /** JSON values equal, numbers by value (6 == 6.0) within [eps]. */
    fun equivalent(a: JsonElement, b: JsonElement, eps: Double = 1e-6): Boolean = when {
        a is JsonObject && b is JsonObject -> a.keys == b.keys && a.keys.all { equivalent(a.getValue(it), b.getValue(it), eps) }
        a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { equivalent(a[it], b[it], eps) }
        a is JsonNull || b is JsonNull -> a is JsonNull && b is JsonNull
        a is JsonPrimitive && b is JsonPrimitive -> {
            val x = a.takeUnless { it.isString }?.doubleOrNull
            val y = b.takeUnless { it.isString }?.doubleOrNull
            if (x != null && y != null) kotlin.math.abs(x - y) <= eps else a.isString == b.isString && a.content == b.content
        }
        else -> false
    }
}

internal fun JsonElement.obj(key: String): JsonObject = jsonObject.getValue(key).jsonObject
internal fun JsonElement.arr(key: String): JsonArray = jsonObject.getValue(key).jsonArray
internal fun JsonElement.num(key: String): Double = jsonObject.getValue(key).jsonPrimitive.double
internal fun JsonElement.int(key: String): Int = jsonObject.getValue(key).jsonPrimitive.int
internal fun JsonElement.str(key: String): String = jsonObject.getValue(key).jsonPrimitive.content
internal fun JsonElement.bool(key: String): Boolean = jsonObject.getValue(key).jsonPrimitive.boolean
internal fun JsonElement.size(): PixelSize = PixelSize(int("width"), int("height"))
internal fun JsonElement.point(): EditPoint = EditPoint(num("x").toFloat(), num("y").toFloat())
internal fun JsonElement.rect(): EditRect = EditRect(num("x").toFloat(), num("y").toFloat(), num("width").toFloat(), num("height").toFloat())
