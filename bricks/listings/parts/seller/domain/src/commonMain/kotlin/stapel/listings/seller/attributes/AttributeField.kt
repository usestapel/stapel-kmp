package stapel.listings.seller.attributes

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * One field of a category's form, as the attribute engine of the server defines it.
 *
 * @property slug the key its answer is sent under.
 * @property type the engine's name of the kind (`int`, `select`, …), as an answer names it on the wire.
 * @property name what the field is called: a translation key when [translatable], else words.
 * @property kind what is asked and how an answer is limited.
 * @property mandatory an answer is always owed; [rules] may ask for one too.
 * @property rules what the other answers change about this field.
 * @property group the section of the form it stands in; null for a field outside any.
 * @property help a sentence under the field: a translation key when [translatable], else words.
 * @property example an answer to show while there is none.
 * @property translatable whether [name] and [help] are translation keys.
 * @property shown false for an answer only the seller and the staff see.
 */
public data class AttributeField(
    val slug: String,
    val type: String,
    val name: String,
    val kind: AttributeKind,
    val mandatory: Boolean = false,
    val rules: List<AttributeRule> = emptyList(),
    val group: String? = null,
    val help: String? = null,
    val example: String? = null,
    val translatable: Boolean = true,
    val shown: Boolean = true,
) {
    /** Whether an answer may be owed at all: always, or under some answers of the other fields. */
    val mayBeRequired: Boolean get() = mandatory || rules.any { it.effect == AttributeEffect.Require }
}

/** What a field asks. */
public sealed interface AttributeKind {
    /**
     * Words.
     *
     * @property minLength the fewest characters, counted as the server counts them (code points).
     * @property maxLength the most characters.
     * @property pattern a regular expression the whole answer matches.
     * @property options answers to pick from.
     * @property closed only one of [options] is an answer.
     * @property multiline the answer may take several lines.
     */
    public data class Text(
        val minLength: Int? = null,
        val maxLength: Int? = null,
        val pattern: String? = null,
        val options: List<String> = emptyList(),
        val closed: Boolean = false,
        val multiline: Boolean = false,
    ) : AttributeKind

    /**
     * A number.
     *
     * @property whole only whole numbers.
     * @property min the least.
     * @property max the most.
     * @property options numbers to pick from.
     * @property closed only one of [options] is an answer.
     * @property prefix what stands before the number: a translation key, or words where nobody translated it.
     * @property postfix what stands after it, a unit for one: a translation key or words, like [prefix].
     */
    public data class Number(
        val whole: Boolean,
        val min: Double? = null,
        val max: Double? = null,
        val options: List<Double> = emptyList(),
        val closed: Boolean = false,
        val prefix: String? = null,
        val postfix: String? = null,
    ) : AttributeKind

    /**
     * Yes or no.
     *
     * @property yes what "yes" is called here, when the field says: a translation key, or words where nobody translated it.
     * @property no what "no" is called here, like [yes].
     */
    public data class Flag(val yes: String? = null, val no: String? = null) : AttributeKind

    /**
     * One or several of a list.
     *
     * @property options what to pick from.
     * @property min the fewest picks.
     * @property max the most picks; null for any number.
     * @property translatable whether the options' labels are translation keys.
     */
    public data class Choice(
        val options: List<AttributeOption>,
        val min: Int = 0,
        val max: Int? = null,
        val translatable: Boolean = true,
    ) : AttributeKind {
        /** At most one pick. */
        val single: Boolean get() = max == 1
    }

    /**
     * One or several terms of a level of a vocabulary, which is read as it is looked through.
     *
     * @property vocabulary the vocabulary.
     * @property level the level the terms are of.
     * @property parent the field whose answer is the term above: only what belongs to it is offered, and another
     *   answer there takes this one away.
     * @property min the fewest picks.
     * @property max the most picks; null for any number.
     * @property number the term is a number and is answered as one.
     * @property prefix what stands before the answer: a translation key, or words where nobody translated it.
     * @property postfix what stands after it, like [prefix].
     */
    public data class Terms(
        val vocabulary: String,
        val level: String,
        val parent: String? = null,
        val min: Int = 0,
        val max: Int? = 1,
        val number: Boolean = false,
        val prefix: String? = null,
        val postfix: String? = null,
    ) : AttributeKind {
        /** At most one pick. */
        val single: Boolean get() = max == 1

        /** The answer [picked] makes, with what the terms are called; null for none. */
        public fun answer(picked: List<AttributeOption>): AttributeValue? = when {
            picked.isEmpty() -> null
            number -> picked.first().code.toDoubleOrNull()?.let { AttributeValue.Number(it) }
            else -> AttributeValue.Terms(picked.map { it.code }, picked.associate { it.code to it.label }, vocabulary, level)
        }
    }

    /**
     * An amount in one of two units.
     *
     * @property units the units an answer may name, the metric one first.
     * @property min the least, in the base unit of [family] (metres for a length), whatever unit the answer names.
     * @property max the most, in the same base unit.
     * @property family the family of units (`length`, `weight`, `area`, `volume`, `temperature`); null when the
     *   field names none, and then the bounds are the server's to check.
     * @property precision the decimal places the server rounds the amount to, in the base unit, before it compares.
     */
    public data class Measure(
        val units: List<String>,
        val min: Double? = null,
        val max: Double? = null,
        val family: String? = null,
        val precision: Int = 2,
    ) : AttributeKind

    /** A caption between fields: nothing is asked. */
    public data object Caption : AttributeKind

    /**
     * A kind this library has no control for: one it does not know, or a field whose rules or vocabulary it cannot
     * read. An answer the listing already holds is kept as it is, whatever it is, and sent back untouched.
     *
     * @property type the engine's name of the kind.
     */
    public data class Unsupported(val type: String) : AttributeKind
}

/**
 * One option of a [AttributeKind.Choice].
 *
 * @property code what an answer holds.
 * @property label what it is called.
 */
public data class AttributeOption(val code: String, val label: String)

/** What a rule does when its condition holds. */
public enum class AttributeEffect {
    /** An answer is owed. */
    Require,

    /** The field is asked only then. */
    Show,

    /** The field is not asked then. */
    Hide,

    /** One option cannot be picked. */
    ForbidOption,

    /** The bounds of a number are replaced. */
    Limit,
}

/**
 * What the other answers change about a field.
 *
 * @property effect what happens.
 * @property all whether every condition must hold, or any one.
 * @property conditions what is asked of the other answers.
 * @property option the option [AttributeEffect.ForbidOption] takes away.
 * @property min the least under [AttributeEffect.Limit].
 * @property max the most under [AttributeEffect.Limit].
 */
public data class AttributeRule(
    val effect: AttributeEffect,
    val all: Boolean,
    val conditions: List<AttributeCondition>,
    val option: String? = null,
    val min: Double? = null,
    val max: Double? = null,
)

/** How a condition reads another answer. */
public enum class AttributeTest {
    /** It is one of the values. */
    In,

    /** It is there and is none of the values. */
    NotIn,

    /** There is an answer. */
    Filled,

    /** There is none. */
    Empty,
}

/**
 * One condition of a rule.
 *
 * @property slug the field it reads; a field the form does not have reads as unanswered.
 * @property test how it is read.
 * @property values what [AttributeTest.In] and [AttributeTest.NotIn] compare with.
 */
public data class AttributeCondition(val slug: String, val test: AttributeTest, val values: List<String> = emptyList())

/** Reads the engine's definition documents; one that names no slug or no kind is left out. */
internal fun parseFields(documents: List<JsonObject>, terms: Boolean): List<AttributeField> = documents.mapNotNull { parseField(it, terms) }

private fun parseField(doc: JsonObject, terms: Boolean): AttributeField? {
    val slug = doc.text("slug") ?: return null
    val config = doc["config"] as? JsonObject ?: return null
    val type = config.text("type") ?: return null
    val rules = parseRules(doc["rules"])
    return AttributeField(
        slug = slug,
        type = type,
        name = doc.text("name") ?: slug,
        // A rule this library cannot read may hide the field or take options away: nothing is offered on a guess.
        kind = if (rules == null) AttributeKind.Unsupported(type) else parseKind(type, config, terms),
        mandatory = doc.flag("mandatory") ?: false,
        rules = rules.orEmpty(),
        group = doc.text("group"),
        help = doc.text("description"),
        example = doc.text("example"),
        translatable = doc.text("translate") != "none",
        shown = (doc.text("visibility") ?: "public") == "public",
    )
}

private fun parseKind(type: String, config: JsonObject, terms: Boolean): AttributeKind = when (type) {
    "string" -> {
        val options = config.list("options").mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        AttributeKind.Text(
            minLength = config.number("minLength")?.toInt(),
            maxLength = config.number("maxLength")?.toInt(),
            pattern = config.text("pattern"),
            options = options,
            // Left out, custom answers are allowed: a list alone only suggests.
            closed = options.isNotEmpty() && config.flag("allowCustom") == false,
            multiline = config.flag("multiline") ?: false,
        )
    }
    "int", "float" -> {
        val options = config.list("options").mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }
        if (config["optionsRef"].present) parseTerms(type, config).takeIf { terms && type == "int" } ?: AttributeKind.Unsupported(type)
        else AttributeKind.Number(
            whole = type == "int",
            min = config.number("min"),
            max = config.number("max"),
            options = options,
            closed = options.isNotEmpty() && config.flag("allowCustom") == false,
            prefix = config.text("prefix"),
            postfix = config.text("postfix"),
        )
    }
    "bool" -> AttributeKind.Flag(config.text("trueLabel"), config.text("falseLabel"))
    "select" -> AttributeKind.Choice(
        options = config.list("options").mapNotNull { option ->
            val row = option as? JsonObject ?: return@mapNotNull null
            val code = row.text("value") ?: return@mapNotNull null
            AttributeOption(code, row.text("label") ?: code)
        },
        min = (config["minSelected"] as? JsonPrimitive)?.intOrNull ?: 0,
        max = (config["maxSelected"] as? JsonPrimitive)?.intOrNull,
        translatable = config.flag("translatable_options") ?: true,
    )
    "convertible_unit" -> AttributeKind.Measure(
        units = listOfNotNull(config.text("unit_m"), config.text("unit_i")),
        min = config.number("min"),
        max = config.number("max"),
        family = config.text("unitType"),
        precision = (config["precision"] as? JsonPrimitive)?.intOrNull?.coerceIn(0, MAX_PRECISION) ?: 2,
    )
    "ref_select" -> parseTerms(type, config).takeIf { terms } ?: AttributeKind.Unsupported(type)
    "header" -> AttributeKind.Caption
    else -> AttributeKind.Unsupported(type)
}

/** A field answered from a vocabulary; null when it does not say which. */
private fun parseTerms(type: String, config: JsonObject): AttributeKind.Terms? {
    val pointer = config["optionsRef"] as? JsonObject ?: return null
    val number = type == "int"
    return AttributeKind.Terms(
        vocabulary = pointer.text("vocabulary") ?: return null,
        level = pointer.text("level") ?: return null,
        parent = pointer.text("parentFeature"),
        min = if (number) 0 else (config["minSelected"] as? JsonPrimitive)?.intOrNull ?: 0,
        // Left out it is one; any number only where the field says so.
        max = if (number || "maxSelected" !in config) 1 else (config["maxSelected"] as? JsonPrimitive)?.intOrNull,
        number = number,
        prefix = config.text("prefix"),
        postfix = config.text("postfix"),
    )
}

/** The rules of a field; null when one of them cannot be read. */
private fun parseRules(raw: JsonElement?): List<AttributeRule>? {
    if (!raw.present) return emptyList()
    val rows = raw as? JsonArray ?: return null
    return rows.map { row ->
        val rule = row as? JsonObject ?: return null
        val effect = when (rule.text("effect")) {
            "require" -> AttributeEffect.Require
            "show" -> AttributeEffect.Show
            "hide" -> AttributeEffect.Hide
            "forbid_option" -> AttributeEffect.ForbidOption
            "limit" -> AttributeEffect.Limit
            else -> return null
        }
        val whenever = rule["when"] as? JsonObject ?: return null
        val all = "all" in whenever
        val conditions = (whenever[if (all) "all" else "any"] as? JsonArray ?: return null).map { c ->
            val condition = c as? JsonObject ?: return null
            val test = when (condition.text("op")) {
                "in" -> AttributeTest.In
                "not_in" -> AttributeTest.NotIn
                "filled" -> AttributeTest.Filled
                "empty" -> AttributeTest.Empty
                else -> return null
            }
            AttributeCondition(condition.text("feature") ?: return null, test, condition.list("values").mapNotNull { (it as? JsonPrimitive)?.content })
        }
        if (conditions.isEmpty()) return null
        AttributeRule(effect, all, conditions, rule.text("option"), rule.number("min"), rule.number("max"))
    }
}

private const val MAX_PRECISION = 9

private val JsonElement?.present: Boolean get() = this != null && this !is JsonNull

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content?.takeIf { it.isNotEmpty() }

private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull

private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.doubleOrNull

private fun JsonObject.list(key: String): List<JsonElement> = this[key] as? JsonArray ?: emptyList()
