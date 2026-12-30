package stapel.listings.seller.attributes

import kotlin.math.abs
import kotlin.math.floor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** One answer of the form. */
public sealed interface AttributeValue {
    /**
     * Words.
     *
     * @property text what was written.
     */
    public data class Text(val text: String) : AttributeValue

    /**
     * A number.
     *
     * @property number the number.
     */
    public data class Number(val number: Double) : AttributeValue

    /**
     * Yes or no.
     *
     * @property on yes.
     */
    public data class Flag(val on: Boolean) : AttributeValue

    /**
     * What was picked from a list.
     *
     * @property codes the picked options, in the order picked.
     */
    public data class Choice(val codes: List<String>) : AttributeValue

    /**
     * What was picked from a vocabulary.
     *
     * @property codes the picked terms, in the order picked.
     * @property labels what they are called, by code, as far as it is known. A name stays with the answer: a term the
     *   vocabulary no longer has is still shown by it.
     * @property vocabulary the vocabulary they are of; null while nothing says.
     * @property level the level of it.
     */
    public data class Terms(
        val codes: List<String>,
        val labels: Map<String, String> = emptyMap(),
        val vocabulary: String? = null,
        val level: String? = null,
    ) : AttributeValue

    /**
     * An amount with its unit.
     *
     * @property amount the amount.
     * @property unit the unit it is in; null for an amount already in the base unit of the field's family, as the
     *   server reads an answer that names none.
     */
    public data class Measure(val amount: Double, val unit: String? = null) : AttributeValue

    /**
     * An answer of a kind this library does not edit, as the server holds it; it is sent back unchanged.
     *
     * @property wire the answer as sent.
     */
    public data class Opaque(val wire: JsonObject) : AttributeValue

    /** Whether nothing was answered. */
    public val blank: Boolean
        get() = when (this) {
            is Text -> text.isBlank()
            is Choice -> codes.isEmpty()
            is Terms -> codes.isEmpty()
            is Number, is Flag, is Measure, is Opaque -> false
        }
}

/** The number as the server writes it: no fraction part of a whole number and no exponent. */
internal fun Double.plain(): String {
    if (floor(this) == this && abs(this) < 1e15) return toLong().toString()
    val text = toString()
    val mark = text.indexOfFirst { it == 'e' || it == 'E' }
    if (mark < 0) return text
    val written = text.substring(0, mark).removePrefix("-")
    val digits = written.replace(".", "")
    val point = (written.indexOf('.').takeIf { it >= 0 } ?: written.length) + text.substring(mark + 1).removePrefix("+").toInt()
    val plain = when {
        point <= 0 -> "0." + "0".repeat(-point) + digits
        point >= digits.length -> digits + "0".repeat(point - digits.length)
        else -> digits.take(point) + "." + digits.drop(point)
    }
    return (if (this < 0) "-" else "") + if ('.' in plain) plain.trimEnd('0').trimEnd('.') else plain
}

/** What a whole number of the wire may be. */
internal val WHOLE_RANGE: ClosedFloatingPointRange<Double> = Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()

/** Whether the draft can carry this answer to a field of the engine's kind [type]. */
internal fun AttributeValue.sendable(type: String): Boolean = when (this) {
    is AttributeValue.Text -> type == "string"
    is AttributeValue.Number -> if (type == "int") floor(number) == number && number in WHOLE_RANGE else type == "float" && number.isFinite()
    is AttributeValue.Flag -> type == "bool"
    is AttributeValue.Choice -> type == "select"
    is AttributeValue.Terms -> type == "ref_select"
    is AttributeValue.Measure -> type == "convertible_unit" && amount.isFinite()
    is AttributeValue.Opaque -> (wire["type"] as? JsonPrimitive)?.content == type
}

/** How the conditions of a rule read this answer: as the server reads it. */
internal fun AttributeValue?.readings(): List<String> = when (this) {
    null -> emptyList()
    is AttributeValue.Text -> listOfNotNull(text.takeIf { it.isNotEmpty() })
    is AttributeValue.Number -> listOf(number.plain())
    is AttributeValue.Flag -> listOf(if (on) "true" else "false")
    is AttributeValue.Choice -> codes
    is AttributeValue.Terms -> codes
    is AttributeValue.Measure -> listOf(amount.plain())
    is AttributeValue.Opaque -> when (val value = wire["value"]) {
        is JsonPrimitive -> if (value is JsonNull || value.content.isEmpty()) emptyList() else listOf(value.content)
        is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content }
        else -> emptyList()
    }
}

/** This answer as the draft carries it (`{"type", "value"}`), for a field of the engine's kind [type]. */
internal fun AttributeValue.toWire(type: String): JsonObject = when (this) {
    is AttributeValue.Text -> wire(type, JsonPrimitive(text))
    is AttributeValue.Number -> wire(type, if (type == "int") JsonPrimitive(number.toLong()) else JsonPrimitive(number))
    is AttributeValue.Flag -> wire(type, JsonPrimitive(on))
    is AttributeValue.Choice -> wire(type, JsonArray(codes.map(::JsonPrimitive)))
    is AttributeValue.Terms -> wire(type, JsonArray(codes.map(::JsonPrimitive)))
    is AttributeValue.Measure -> JsonObject(
        buildMap {
            put("type", JsonPrimitive(type))
            put("value", JsonPrimitive(amount))
            unit?.let { put("unit", JsonPrimitive(it)) }
        },
    )
    is AttributeValue.Opaque -> wire
}

private fun wire(type: String, value: JsonElement) = JsonObject(mapOf("type" to JsonPrimitive(type), "value" to value))

private fun JsonArray.words(): List<String> = mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

/** The answers without what the server does not hold with them: what a term is called, and where it is from. */
internal fun Map<String, AttributeValue>.bare(): Map<String, AttributeValue> =
    mapValues { (_, value) -> if (value is AttributeValue.Terms) AttributeValue.Terms(value.codes) else value }

/** The answer a draft carries as [wire]; null when it carries none. */
internal fun attributeValueOf(wire: JsonObject): AttributeValue? {
    val value = wire["value"]
    if (value == null || value is JsonNull) return null
    val primitive = value as? JsonPrimitive
    return when ((wire["type"] as? JsonPrimitive)?.content) {
        "string" -> primitive?.takeIf { it.isString }?.let { AttributeValue.Text(it.content) }
        "int", "float" -> primitive?.takeIf { !it.isString }?.doubleOrNull?.let { AttributeValue.Number(it) }
        "bool" -> primitive?.booleanOrNull?.let { AttributeValue.Flag(it) }
        "select" -> (value as? JsonArray)?.let { AttributeValue.Choice(it.words()) }
        "ref_select" -> (value as? JsonArray)?.let { AttributeValue.Terms(it.words()) }
        "convertible_unit" -> primitive?.takeIf { !it.isString }?.doubleOrNull?.let { amount ->
            AttributeValue.Measure(amount, (wire["unit"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content)
        }
        else -> null
    } ?: AttributeValue.Opaque(wire)
}
