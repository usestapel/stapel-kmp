package stapel.listings.seller.attributes

import kotlin.math.abs
import kotlin.math.floor
import kotlinx.serialization.json.JsonObject
import stapel.listings.model.MeasureUnits

/**
 * What the other answers make of one field right now.
 *
 * @property visible the field is asked.
 * @property required an answer is owed.
 * @property forbidden options that cannot be picked.
 * @property min the least a number may be, when a rule or the field says.
 * @property max the most.
 */
public data class AttributeState(
    val visible: Boolean = true,
    val required: Boolean = false,
    val forbidden: Set<String> = emptySet(),
    val min: Double? = null,
    val max: Double? = null,
)

/** Why an answer is refused, by this library or by the server. */
public enum class AttributeProblem {
    /** An answer is owed and there is none. */
    Missing,

    /** Too small, too short or too few. */
    Below,

    /** Too large, too long or too many. */
    Above,

    /** Not written the way the field asks. */
    Format,

    /** Not one of the options. */
    NotAnOption,

    /** An answer is owed and this library has no control for the field. */
    Unsupported,

    /** Refused by the server for a reason this library has no word for. */
    Refused,
    ;

    /** Lookups. */
    public companion object {
        /** The problem the server's validation code [code] names (`mandatory_missing`, `below_minimum`, …). */
        public fun of(code: String?): AttributeProblem = when (code) {
            "mandatory_missing" -> Missing
            "below_minimum", "description_too_short" -> Below
            "above_maximum", "description_too_long" -> Above
            "invalid_format", "invalid_type" -> Format
            "not_in_options", "not_allowed" -> NotAnOption
            else -> Refused
        }
    }
}

/**
 * One refused answer.
 *
 * @property slug the field.
 * @property problem why.
 * @property bound the limit that was passed, for [AttributeProblem.Below] and [AttributeProblem.Above].
 */
public data class AttributeIssue(val slug: String, val problem: AttributeProblem, val bound: Double? = null)

/**
 * A section of the form.
 *
 * @property name what the section is called, as the fields name it; null for the fields outside any.
 * @property fields its fields, in the form's order.
 */
public data class AttributeGroup(val name: String?, val fields: List<AttributeField>) {
    /** Whether a field of this section is owed whatever the other answers are. */
    val mandatory: Boolean get() = fields.any { it.mandatory }
}

/**
 * What a change of category kept.
 *
 * @property kept the answers the new form takes.
 * @property dropped how many answers it does not.
 */
public data class AttributeRetention(val kept: Map<String, AttributeValue>, val dropped: Int)

/**
 * The form of a category: its fields and the rules between them. Everything is read off the answers given; nothing
 * is kept between calls.
 *
 * @property fields the fields in the order the form shows them.
 */
public class AttributeSchema(public val fields: List<AttributeField>) {
    private val bySlug: Map<String, AttributeField> = fields.associateBy { it.slug }

    /** The sections in the order their first field appears. */
    public val groups: List<AttributeGroup> = fields.groupBy { it.group }.map { (name, fields) -> AttributeGroup(name, fields) }

    /** The field answered under [slug]. */
    public fun field(slug: String): AttributeField? = bySlug[slug]

    /** What [values] make of every field. */
    public fun states(values: Map<String, AttributeValue>): Map<String, AttributeState> {
        // What cannot be sent is no answer to the server, and the rules are read as the server reads them.
        val readings = fields.associate { it.slug to values[it.slug]?.takeIf { value -> value.sendable(it.type) }.readings() }
        return fields.associate { it.slug to stateOf(it) { slug -> readings[slug].orEmpty() } }
    }

    /**
     * What is wrong with [values]: one issue per refused field, in the form's order. A field that is not asked owes
     * nothing and is not checked.
     */
    public fun check(values: Map<String, AttributeValue>): List<AttributeIssue> {
        val states = states(values)
        return fields.mapNotNull { field ->
            val state = states.getValue(field.slug)
            if (!state.visible) null else issueOf(field, state, values[field.slug]?.takeUnless { it.blank })
        }
    }

    /** What of [values] cannot be sent at all, for the fields that are asked: the draft does not hold it, whatever is saved. */
    internal fun unsent(values: Map<String, AttributeValue>): List<AttributeIssue> =
        check(values).filter { issue -> values[issue.slug]?.let { !it.blank && !it.sendable(fieldType(issue.slug)) } == true }

    private fun fieldType(slug: String): String = bySlug.getValue(slug).type

    /**
     * The answers to send: those of the fields that are asked, in the draft's form (`{"type", "value"}` by slug). An
     * answer to a field the form does not have is left out, for the server refuses it, and so is one the wire cannot
     * carry (a whole number beyond 32 bits, text in place of a number): [check] names it, and the others are sent.
     */
    public fun toWire(values: Map<String, AttributeValue>): Map<String, JsonObject> {
        val states = states(values)
        val out = LinkedHashMap<String, JsonObject>()
        for (field in fields) {
            val value = values[field.slug]?.takeUnless { it.blank } ?: continue
            if (field.kind == AttributeKind.Caption || !states.getValue(field.slug).visible || !value.sendable(field.type)) continue
            out[field.slug] = value.toWire(field.type)
        }
        return out
    }

    /**
     * The answers of [values] this form takes; the rest is counted. An answer is taken when it is of the kind the
     * field asks and passes the field's own checks; that another one is missing is no reason to drop it. One kept
     * unread ([AttributeValue.Opaque]) is read again for a field that has a control here.
     *
     * A field without a control keeps nothing of [values]: its answer can be neither judged nor taken back here, so
     * one that came from another form would stand in the way of publishing for good. What the listing holds under
     * this very form is given as [stored] (the draft's answers as sent, by slug), and goes back untouched, unless the
     * field is of another type by now: the server would refuse it for good.
     */
    public fun retain(values: Map<String, AttributeValue>, stored: Map<String, JsonObject> = emptyMap()): AttributeRetention {
        val kept = LinkedHashMap<String, AttributeValue>()
        for (field in fields) {
            if (field.kind is AttributeKind.Unsupported) {
                stored[field.slug]?.takeIf { attributeValueOf(it) != null }?.let(AttributeValue::Opaque)?.takeIf { it.sendable(field.type) }?.let { kept[field.slug] = it }
                continue
            }
            val given = values[field.slug]?.takeUnless { it.blank } ?: continue
            val value = if (given is AttributeValue.Opaque) attributeValueOf(given.wire) ?: continue else given
            if (fits(field.kind, value) && issueOf(field, AttributeState(), value) == null) kept[field.slug] = placed(field.kind, value)
        }
        return AttributeRetention(kept, values.count { (slug, value) -> !value.blank && slug !in kept })
    }

    /** Terms picked from one level are no answer to a field of another; those of a listing just read are of the field they answer. */
    private fun placed(kind: AttributeKind, value: AttributeValue): AttributeValue =
        if (kind is AttributeKind.Terms && value is AttributeValue.Terms) value.copy(vocabulary = kind.vocabulary, level = kind.level) else value

    private fun stateOf(field: AttributeField, read: (String) -> List<String>): AttributeState {
        if (field.kind == AttributeKind.Caption) return AttributeState()
        val matched = field.rules.filter { rule ->
            val hits = rule.conditions.map { holds(it, read(it.slug)) }
            if (rule.all) hits.all { it } else hits.any { it }
        }
        val visible = matched.none { it.effect == AttributeEffect.Hide } &&
            (field.rules.none { it.effect == AttributeEffect.Show } || matched.any { it.effect == AttributeEffect.Show })
        // The last limit that holds replaces the bounds the field has, as the server does: it gives a field no bound
        // of a kind it has none of.
        val limit = matched.lastOrNull { it.effect == AttributeEffect.Limit }
        val number = field.kind as? AttributeKind.Number
        val measure = field.kind as? AttributeKind.Measure
        val min = number?.min ?: measure?.min
        val max = number?.max ?: measure?.max
        return AttributeState(
            visible = visible,
            required = visible && (field.mandatory || matched.any { it.effect == AttributeEffect.Require }),
            forbidden = matched.filter { it.effect == AttributeEffect.ForbidOption }.mapNotNull { it.option }.toSet(),
            min = min?.let { limit?.min ?: it },
            max = max?.let { limit?.max ?: it },
        )
    }

    private fun holds(condition: AttributeCondition, readings: List<String>): Boolean = when (condition.test) {
        AttributeTest.Filled -> readings.isNotEmpty()
        AttributeTest.Empty -> readings.isEmpty()
        AttributeTest.In -> readings.any { it in condition.values }
        AttributeTest.NotIn -> readings.isNotEmpty() && readings.none { it in condition.values }
    }

    private fun issueOf(field: AttributeField, state: AttributeState, value: AttributeValue?): AttributeIssue? {
        fun issue(problem: AttributeProblem, bound: Number? = null) = AttributeIssue(field.slug, problem, bound?.toDouble())
        val kind = field.kind
        if (kind == AttributeKind.Caption) return null
        if (value == null) {
            return when {
                !state.required -> null
                kind is AttributeKind.Unsupported -> issue(AttributeProblem.Unsupported)
                else -> issue(AttributeProblem.Missing)
            }
        }
        // What this library cannot draw it cannot judge either: the answer the listing holds stands.
        if (kind is AttributeKind.Unsupported) return if (value.sendable(field.type)) null else issue(AttributeProblem.Unsupported)
        if (value is AttributeValue.Opaque) return null
        if (!fits(kind, value)) return issue(AttributeProblem.Format)
        return when (kind) {
            is AttributeKind.Text -> {
                val text = (value as AttributeValue.Text).text
                val length = text.symbols()
                when {
                    kind.minLength != null && length < kind.minLength -> issue(AttributeProblem.Below, kind.minLength)
                    kind.maxLength != null && length > kind.maxLength -> issue(AttributeProblem.Above, kind.maxLength)
                    kind.pattern != null && matchesWhole(kind.pattern, text) == false -> issue(AttributeProblem.Format)
                    kind.closed && text !in kind.options -> issue(AttributeProblem.NotAnOption)
                    else -> null
                }
            }
            is AttributeKind.Number -> {
                val number = (value as AttributeValue.Number).number
                // A whole number is also held to what the wire takes, whether the field has bounds or not.
                val min = if (kind.whole) maxOf(state.min ?: WHOLE_RANGE.start, WHOLE_RANGE.start) else state.min
                val max = if (kind.whole) minOf(state.max ?: WHOLE_RANGE.endInclusive, WHOLE_RANGE.endInclusive) else state.max
                when {
                    kind.whole && floor(number) != number -> issue(AttributeProblem.Format)
                    min != null && number < min -> issue(AttributeProblem.Below, min)
                    max != null && number > max -> issue(AttributeProblem.Above, max)
                    !number.isFinite() -> issue(AttributeProblem.Format)
                    kind.closed && number !in kind.options -> issue(AttributeProblem.NotAnOption)
                    else -> null
                }
            }
            is AttributeKind.Choice -> {
                val codes = (value as AttributeValue.Choice).codes
                val known = kind.options.mapTo(HashSet()) { it.code }
                when {
                    codes.size < kind.min -> issue(AttributeProblem.Below, kind.min)
                    kind.max != null && codes.size > kind.max -> issue(AttributeProblem.Above, kind.max)
                    codes.toSet().size != codes.size -> issue(AttributeProblem.Format)
                    codes.any { it !in known || it in state.forbidden } -> issue(AttributeProblem.NotAnOption)
                    else -> null
                }
            }
            is AttributeKind.Terms -> {
                // Which terms there are only the vocabulary knows: the server checks that.
                val codes = (value as? AttributeValue.Terms)?.codes
                when {
                    codes == null -> issue(AttributeProblem.Format).takeUnless { value.sendable(field.type) }
                    codes.size < kind.min -> issue(AttributeProblem.Below, kind.min)
                    kind.max != null && codes.size > kind.max -> issue(AttributeProblem.Above, kind.max)
                    codes.toSet().size != codes.size -> issue(AttributeProblem.Format)
                    codes.any { it in state.forbidden } -> issue(AttributeProblem.NotAnOption)
                    else -> null
                }
            }
            is AttributeKind.Measure -> {
                val measure = value as AttributeValue.Measure
                // The bounds are in the family's base unit: the amount is brought there, as the server does, and a
                // bound is named back in the unit the seller wrote in. Without a known family the server checks.
                val family = MeasureUnits.families[kind.family]
                val unit = measure.unit
                val base = when {
                    unit == null -> measure.amount
                    else -> family?.toBase(measure.amount, unit)
                }?.rounded(kind.precision)
                fun refused(at: Double): Boolean = (state.min != null && at < state.min) || (state.max != null && at > state.max)
                when {
                    unit != null && kind.units.isNotEmpty() && unit !in kind.units -> issue(AttributeProblem.NotAnOption)
                    base != null && state.min != null && base < state.min -> issue(AttributeProblem.Below, named(state.min, up = true, unit, family, kind.precision, ::refused))
                    base != null && state.max != null && base > state.max -> issue(AttributeProblem.Above, named(state.max, up = false, unit, family, kind.precision, ::refused))
                    !measure.amount.isFinite() || base?.isFinite() == false -> issue(AttributeProblem.Format)
                    else -> null
                }
            }
            is AttributeKind.Flag, AttributeKind.Caption, is AttributeKind.Unsupported -> null
        }
    }

    /** Whether [value] is an answer of [kind] at all. */
    private fun fits(kind: AttributeKind, value: AttributeValue): Boolean = when (kind) {
        is AttributeKind.Text -> value is AttributeValue.Text
        is AttributeKind.Number -> value is AttributeValue.Number
        is AttributeKind.Flag -> value is AttributeValue.Flag
        is AttributeKind.Choice -> value is AttributeValue.Choice
        is AttributeKind.Terms -> if (kind.number) value is AttributeValue.Number else value is AttributeValue.Terms && (value.vocabulary ?: kind.vocabulary) == kind.vocabulary && (value.level ?: kind.level) == kind.level
        is AttributeKind.Measure -> value is AttributeValue.Measure
        AttributeKind.Caption -> false
        is AttributeKind.Unsupported -> value is AttributeValue.Opaque
    }

    /** Builders. */
    public companion object {
        /** A form without fields. */
        public val Empty: AttributeSchema = AttributeSchema(emptyList())

        /**
         * The form the engine's definition documents describe (the answer of the category's features read, one
         * document per field). A document without a slug or a kind is left out; a kind or a rule this library does
         * not know makes its field [AttributeKind.Unsupported], and so does a vocabulary where there are no [terms].
         *
         * @param terms whether the app reads vocabularies ([stapel.listings.seller.ListingTermsSource]).
         */
        public fun parse(documents: List<JsonObject>, terms: Boolean = true): AttributeSchema = AttributeSchema(parseFields(documents, terms))

        /** The answers a draft carries, by slug; one that holds nothing is left out. */
        public fun answers(wire: Map<String, JsonObject>): Map<String, AttributeValue> {
            val out = LinkedHashMap<String, AttributeValue>()
            for ((slug, entry) in wire) attributeValueOf(entry)?.let { out[slug] = it }
            return out
        }
    }
}

/** The decimals a bound is named with, more when it is so small that these would say nothing of it. */
private const val SHOWN_PRECISION = 4
private const val FINEST_PRECISION = 9

/**
 * The [bound] of a measure in [unit], as the seller is told it: written short, and never a number that is itself
 * [refused]; where rounding would name one, the next one inside the bounds is named ([up] for the least).
 */
private fun named(bound: Double, up: Boolean, unit: String?, family: MeasureUnits.Family?, precision: Int, refused: (Double) -> Boolean): Double {
    if (unit == null || family == null) return bound
    val exact = family.fromBase(bound, unit)
    var places = SHOWN_PRECISION
    while (places < FINEST_PRECISION && exact != 0.0 && abs(exact) < 100 / tenTo(places)) places++
    val near = exact.rounded(places)
    if (family.toBase(near, unit)?.rounded(precision)?.let(refused) != true) return near
    return (if (up) near + 1 / tenTo(places) else near - 1 / tenTo(places)).rounded(places)
}

private fun tenTo(places: Int): Double {
    var scale = 1.0
    repeat(places) { scale *= 10 }
    return scale
}

/** Above this a double has no decimals left to round. */
private const val NO_DECIMALS = 4503599627370496.0

/**
 * This number at [places] decimals, as the server rounds: to the nearest of what the number exactly is (1.115 is a
 * little less than it reads), and only a true tie to the even neighbour.
 */
internal fun Double.rounded(places: Int): Double {
    val scale = tenTo(places)
    val size = abs(this)
    val scaled = size * scale
    if (!(scaled < NO_DECIMALS)) return this
    val whole = floor(scaled)
    val half = scaled - whole - 0.5
    val up = when {
        half != 0.0 -> half > 0
        else -> productError(size, scale, scaled).let { if (it != 0.0) it > 0 else whole % 2 != 0.0 }
    }
    val out = (if (up) whole + 1 else whole) / scale
    return if (this < 0) -out else out
}

/** What rounding took from the exact product of [a] and [b] when it became [product] (Dekker). */
private fun productError(a: Double, b: Double, product: Double): Double {
    val aHigh = (a * SPLIT).let { it - (it - a) }
    val bHigh = (b * SPLIT).let { it - (it - b) }
    val aLow = a - aHigh
    val bLow = b - bHigh
    return ((aHigh * bHigh - product) + aHigh * bLow + aLow * bHigh) + aLow * bLow
}

private const val SPLIT = 134217729.0

/** The length the server counts: a character outside the basic plane is one. */
internal fun String.symbols(): Int = count { !it.isLowSurrogate() }

/** Whether the whole of [text] matches [pattern]; null when the pattern cannot be read here, which is nobody's mistake. */
private fun matchesWhole(pattern: String, text: String): Boolean? = try {
    Regex(pattern).matches(text)
} catch (_: IllegalArgumentException) {
    null
}
