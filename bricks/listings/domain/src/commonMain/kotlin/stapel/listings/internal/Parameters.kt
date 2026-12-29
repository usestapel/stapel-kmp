package stapel.listings.internal

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import stapel.listings.model.ListingParameter
import stapel.listings.model.ListingText
import stapel.listings.model.MeasureUnits
import stapel.listings.model.ParameterValue
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.truncate
import kotlin.time.Instant

/** The stored parameters as the domain's, in the catalogue's order. A row that cannot be read, or holds no answer, is left out. */
internal fun parameters(rows: List<JsonElement>): List<ListingParameter> =
    rows.mapNotNull { it as? JsonObject }.sortedByOrder().mapNotNull { row -> row.text("slug")?.let { parameter(it, row) } }

private fun List<JsonObject>.sortedByOrder(): List<JsonObject> = sortedBy { (it["order"] as? JsonPrimitive)?.longOrNull ?: Long.MAX_VALUE }

/**
 * Which texts of a stored row are translation keys. The server leaves the flag out for its default, "all":
 * an absent flag means the name and the values are keys.
 */
private class Keys(row: JsonObject) {
    private val mode = row.text("translate")
    val name: Boolean = mode != "none"
    val values: Boolean = mode != "none" && mode != "title"
}

private fun parameter(slug: String, row: JsonObject): ListingParameter? {
    val keys = Keys(row)
    val value = if (row.flag("redacted") == true) {
        ParameterValue.Withheld.takeIf { row.flag("present") == true }
    } else {
        value(row, keys)
    }
    return value?.let { ListingParameter(slug, row.text("name")?.let { name -> ListingText(name, keys.name) }, it) }
}

private fun value(row: JsonObject, keys: Keys): ParameterValue? = when (row.text("type")) {
    "string" -> row.text("value")?.let { ParameterValue.Words(listOf(ListingText(it, false)), prefix = row.key("prefix", keys), unit = row.key("postfix", keys)) }
    "int" -> row.number("value")?.let { quantity(row, keys, truncate(it), decimals = 0, scaledDecimals = row.precision(1)) }
    "float" -> row.number("value")?.let { quantity(row, keys, it, decimals = row.precision(2), scaledDecimals = row.precision(2)) }
    "convertible_unit" -> row.number("value")?.let { measure(row, keys, it) }
    "bool" -> row.flag("value")?.let { on -> ParameterValue.Flag(on, row.key(if (on) "trueLabel" else "falseLabel", keys)) }
    "select" -> choice(row, labelsAreKeys = keys.values)
    // The names of a vocabulary are its own words, never keys.
    "ref_select" -> choice(row, labelsAreKeys = false)?.copy(prefix = row.key("prefix", keys), unit = row.key("postfix", keys))
    "ref_hierarchical_select" -> choice(row, labelsAreKeys = false)?.copy(path = true)
    "hierarchical_select" -> choice(row, labelsAreKeys = keys.values)?.copy(path = true)
    "date" -> (row["value"] as? JsonPrimitive)?.longOrNull?.let { ParameterValue.Day(Instant.fromEpochSeconds(it)) }
    "hex_color" -> colour(row, keys)
    "header" -> row.text("name")?.let { ParameterValue.Heading }
    "group" -> group(row)
    else -> null
}

/** A number at or above this is grouped even without a unit; below it, it may be a year. */
private const val GROUPED_FROM = 10_000

private const val THOUSAND = 1000.0

private fun quantity(row: JsonObject, keys: Keys, value: Double, decimals: Int, scaledDecimals: Int): ParameterValue {
    val prefix = row.key("prefix", keys)
    val unit = row.key("postfix", keys)
    val thousands = row.key("postfix1000", keys)
    if (thousands != null && abs(value) >= THOUSAND) {
        return ParameterValue.Number(fixed(value / THOUSAND, scaledDecimals).withoutTail(), grouped = true, prefix = prefix, unit = thousands)
    }
    val grouped = prefix != null || unit != null || thousands != null || abs(value) >= GROUPED_FROM
    return ParameterValue.Number(fixed(value, decimals), grouped, prefix, unit)
}

/** A measure is stored in the base unit of its family and shown in the unit the category offers. */
private fun measure(row: JsonObject, keys: Keys, base: Double): ParameterValue {
    val family = MeasureUnits.families[row.text("unitType")]
    val code = listOfNotNull(row.text("unit_m"), row.text("unit_i")).firstOrNull { family == null || it in family.units } ?: family?.base
    val shown = if (family == null || code == null) base else family.fromBase(base, code)
    val unit = code?.let { ListingText("feature.unit.$it", isKey = true, fallback = MeasureUnits.symbol(it)) }
    return ParameterValue.Number(fixed(shown, row.precision(2)).withoutTail(), grouped = true, prefix = row.key("prefix", keys), unit = unit)
}

/** The labels stored beside the option codes; the codes themselves when the two do not line up. */
private fun choice(row: JsonObject, labelsAreKeys: Boolean): ParameterValue.Words? {
    val codes = when (val value = row["value"]) {
        is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.textOrNull() }
        is JsonPrimitive -> listOfNotNull(value.textOrNull())
        else -> emptyList()
    }
    if (codes.isEmpty()) return null
    val labels = (row["labels"] as? JsonArray)?.map { (it as? JsonPrimitive)?.textOrNull() }?.takeIf { it.size == codes.size }
    return ParameterValue.Words(codes.mapIndexed { i, code -> labels?.get(i)?.let { ListingText(it, labelsAreKeys) } ?: ListingText(code, false) })
}

private fun colour(row: JsonObject, keys: Keys): ParameterValue? {
    // The colour's parts are the row's own fields; a row written as an answer nests them under `value`.
    val at = row["value"] as? JsonObject ?: row
    val hex = at.text("hex")?.takeIf(HEX::matches)
    val label = at.text("label")?.let { ListingText(it, keys.values) } ?: (at.text("simple") ?: hex)?.let { ListingText(it, false) }
    return label?.let { ParameterValue.Colour(it, hex) }
}

private val HEX = Regex("#[0-9a-fA-F]{6}")

private fun group(row: JsonObject): ParameterValue? {
    val rows = (row["value"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { cells ->
        cells.entries.mapNotNull { (slug, cell) -> (cell as? JsonObject)?.let { slug to it } }
            .sortedBy { (it.second["order"] as? JsonPrimitive)?.longOrNull ?: Long.MAX_VALUE }
            .mapNotNull { (slug, cell) -> parameter(slug, cell) }
    }.filter { it.isNotEmpty() }
    return rows.takeIf { it.isNotEmpty() }?.let { ParameterValue.Group(it) }
}

private fun JsonPrimitive.textOrNull(): String? = takeIf { it !is JsonNull }?.content?.ifBlank { null }

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.textOrNull()

private fun JsonObject.key(name: String, keys: Keys): ListingText? = text(name)?.let { ListingText(it, keys.values) }

private fun JsonObject.flag(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

private fun JsonObject.number(name: String): Double? = (this[name] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

private fun JsonObject.precision(default: Int): Int = (this["precision"] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }?.coerceAtMost(MAX_DECIMALS)?.toInt() ?: default

private const val MAX_DECIMALS = 6L

/** [value] with exactly [decimals] decimals, as plain digits (never an exponent). */
internal fun fixed(value: Double, decimals: Int): String {
    val scale = 10.0.pow(decimals)
    // Half away from zero, as people round; `round` would take it to the even neighbour.
    val scaled = floor(abs(value) * scale + 0.5)
    if (scaled >= Long.MAX_VALUE.toDouble()) return value.toString()
    val digits = scaled.toLong().toString().padStart(decimals + 1, '0')
    val sign = if (value < 0 && scaled > 0) "-" else ""
    val whole = digits.dropLast(decimals)
    return if (decimals == 0) "$sign$digits" else "$sign$whole.${digits.takeLast(decimals)}"
}

private fun String.withoutTail(): String = if ('.' in this) trimEnd('0').trimEnd('.') else this
