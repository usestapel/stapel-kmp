package stapel.listings.seller.attributes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** The fields of a category as the server describes them. */
internal fun fields(json: String): List<JsonObject> = Json.parseToJsonElement(json).jsonArray.map { it.jsonObject }

internal const val FORM = """[
  {"slug":"about","name":"About","config":{"type":"header"},"group":"Basics"},
  {"slug":"kind","name":"Kind","mandatory":true,"group":"Basics","config":{"type":"select","maxSelected":1,
    "options":[{"value":"new","label":"New"},{"value":"used","label":"Used"},{"value":"parts","label":"For parts"}]}},
  {"slug":"age","name":"Age","group":"Basics","config":{"type":"int","min":0,"max":50,"postfix":"y"},
    "rules":[{"effect":"show","when":{"all":[{"feature":"kind","op":"in","values":["used","parts"]}]}},
             {"effect":"require","when":{"all":[{"feature":"kind","op":"in","values":["used"]}]}},
             {"effect":"limit","min":1,"max":30,"when":{"any":[{"feature":"kind","op":"in","values":["parts"]}]}}]},
  {"slug":"colour","name":"Colour","group":"Look","config":{"type":"select","minSelected":0,
    "options":[{"value":"red","label":"Red"},{"value":"blue","label":"Blue"}]},
    "rules":[{"effect":"forbid_option","option":"red","when":{"all":[{"feature":"kind","op":"not_in","values":["new"]}]}}]},
  {"slug":"note","name":"Note","group":"Look","config":{"type":"string","minLength":2,"maxLength":5,"pattern":"[a-z]+"}},
  {"slug":"boxed","name":"Boxed","group":"Look","config":{"type":"bool"}},
  {"slug":"length","name":"Length","group":"Look","config":{"type":"convertible_unit","unitType":"length","unit_m":"cm","unit_i":"in","min":0.5,"max":3}},
  {"slug":"made","name":"Made","group":"Look","config":{"type":"date"}},
  {"slug":"odd","name":"Odd","group":"Look","config":{"type":"string"},"rules":[{"effect":"sparkle"}]}
]"""

class AttributeSchemaTest {
    private val schema = AttributeSchema.parse(fields(FORM))

    private fun choice(vararg codes: String) = AttributeValue.Choice(codes.toList())

    @Test
    fun fieldsAreReadInOrderWithTheirKinds() {
        assertEquals(listOf("about", "kind", "age", "colour", "note", "boxed", "length", "made", "odd"), schema.fields.map { it.slug })
        assertEquals(AttributeKind.Caption, schema.field("about")?.kind)
        assertTrue(assertIs<AttributeKind.Choice>(schema.field("kind")?.kind).single)
        assertFalse(assertIs<AttributeKind.Choice>(schema.field("colour")?.kind).single)
        assertTrue(assertIs<AttributeKind.Number>(schema.field("age")?.kind).whole)
        assertEquals(listOf("cm", "in"), assertIs<AttributeKind.Measure>(schema.field("length")?.kind).units)
        // A kind this library does not draw, and a rule it cannot read, are never offered on a guess.
        assertEquals(AttributeKind.Unsupported("date"), schema.field("made")?.kind)
        assertEquals(AttributeKind.Unsupported("string"), schema.field("odd")?.kind)
    }

    @Test
    fun groupsKeepTheFormsOrderAndKnowWhetherAnAnswerMayBeOwed() {
        assertEquals(listOf("Basics", "Look"), schema.groups.map { it.name })
        assertEquals(listOf(true, false), schema.groups.map { it.mayBeRequired })
    }

    @Test
    fun rulesShowRequireLimitAndForbid() {
        val untouched = schema.states(emptyMap())
        assertFalse(untouched.getValue("age").visible)
        assertTrue(untouched.getValue("kind").required)
        // Nothing answered is not "not in": an empty answer forbids nothing.
        assertEquals(emptySet(), untouched.getValue("colour").forbidden)

        val used = schema.states(mapOf("kind" to choice("used")))
        assertEquals(AttributeState(visible = true, required = true, min = 0.0, max = 50.0), used.getValue("age"))
        assertEquals(setOf("red"), used.getValue("colour").forbidden)

        val parts = schema.states(mapOf("kind" to choice("parts")))
        assertEquals(AttributeState(visible = true, required = false, min = 1.0, max = 30.0), parts.getValue("age"))
    }

    @Test
    fun checkNamesWhatIsOwedAndWhatIsWrong() {
        assertEquals(listOf(AttributeIssue("kind", AttributeProblem.Missing)), schema.check(emptyMap()))
        assertEquals(listOf(AttributeIssue("age", AttributeProblem.Missing)), schema.check(mapOf("kind" to choice("used"))))
        val wrong = mapOf(
            "kind" to choice("parts"),
            "age" to AttributeValue.Number(40.0),
            "colour" to choice("red"),
            "note" to AttributeValue.Text("a"),
            "length" to AttributeValue.Measure(2.0, "cm"),
        )
        assertEquals(
            listOf(
                AttributeIssue("age", AttributeProblem.Above, 30.0),
                AttributeIssue("colour", AttributeProblem.NotAnOption),
                AttributeIssue("note", AttributeProblem.Below, 2.0),
                AttributeIssue("length", AttributeProblem.Below, 50.0),
            ),
            schema.check(wrong),
        )
        assertEquals(listOf(AttributeIssue("note", AttributeProblem.Format)), schema.check(mapOf("kind" to choice("new"), "note" to AttributeValue.Text("AB1"))))
        assertEquals(listOf(AttributeIssue("age", AttributeProblem.Format)), schema.check(mapOf("kind" to choice("used"), "age" to AttributeValue.Number(1.5))))
        assertEquals(
            listOf(AttributeIssue("kind", AttributeProblem.Above, 1.0), AttributeIssue("age", AttributeProblem.Missing)),
            schema.check(mapOf("kind" to choice("new", "used"))),
        )
    }

    @Test
    fun aMeasureIsHeldToItsBoundsInTheBaseUnit() {
        // The field's bounds are half a metre to three metres; the seller writes centimetres or inches.
        fun length(amount: Double, unit: String?) = schema.check(mapOf("kind" to choice("new"), "length" to AttributeValue.Measure(amount, unit)))
        assertEquals(emptyList(), length(180.0, "cm"))
        assertEquals(emptyList(), length(70.0, "in"))
        // What is refused names the bound in the unit the seller wrote in.
        assertEquals(listOf(AttributeIssue("length", AttributeProblem.Below, 50.0)), length(2.0, "cm"))
        assertEquals(listOf(AttributeIssue("length", AttributeProblem.Above, 300.0)), length(400.0, "cm"))
        assertEquals(listOf(AttributeIssue("length", AttributeProblem.Above, 118.1102)), length(200.0, "in"))
        // The server rounds in the base unit before it compares: 49.9 cm is half a metre.
        assertEquals(emptyList(), length(49.9, "cm"))
        // An answer that names no unit is in the base unit already.
        assertEquals(emptyList(), length(2.0, null))
        assertEquals(listOf(AttributeIssue("length", AttributeProblem.Above, 3.0)), length(180.0, null))
        assertEquals(listOf(AttributeIssue("length", AttributeProblem.NotAnOption)), length(1.0, "km"))
        // A family this library does not know leaves the bounds to the server.
        val odd = AttributeSchema.parse(fields("""[{"slug":"glow","name":"Glow","config":{"type":"convertible_unit","unitType":"luminance","unit_m":"nt","min":5}}]"""))
        assertEquals(emptyList(), odd.check(mapOf("glow" to AttributeValue.Measure(1.0, "nt"))))
        val kind = assertIs<AttributeKind.Measure>(schema.field("length")?.kind)
        assertEquals("length" to 2, kind.family to kind.precision)
    }

    @Test
    fun aHiddenAnswerIsNeitherCheckedNorSent() {
        val values = mapOf("kind" to choice("new"), "age" to AttributeValue.Number(999.0), "boxed" to AttributeValue.Flag(true))
        assertEquals(emptyList(), schema.check(values))
        assertEquals(setOf("kind", "boxed"), schema.toWire(values).keys)
    }

    @Test
    fun answersCrossTheWireAndBack() {
        val values = mapOf(
            "kind" to choice("used"),
            "age" to AttributeValue.Number(3.0),
            "colour" to choice("blue"),
            "note" to AttributeValue.Text("abc"),
            "boxed" to AttributeValue.Flag(false),
            "length" to AttributeValue.Measure(12.5, "cm"),
        )
        val wire = schema.toWire(values)
        assertEquals("""{"type":"select","value":["used"]}""", wire.getValue("kind").toString())
        assertEquals("""{"type":"int","value":3}""", wire.getValue("age").toString())
        assertEquals("""{"type":"bool","value":false}""", wire.getValue("boxed").toString())
        assertEquals("""{"type":"convertible_unit","value":12.5,"unit":"cm"}""", wire.getValue("length").toString())
        assertEquals(values, AttributeSchema.answers(wire))
    }

    @Test
    fun aBlankAnswerIsNoAnswer() {
        val values = mapOf("kind" to choice(), "note" to AttributeValue.Text("  "))
        assertEquals(listOf(AttributeIssue("kind", AttributeProblem.Missing)), schema.check(values))
        assertEquals(emptyMap(), schema.toWire(values))
    }

    @Test
    fun anotherCategoryKeepsTheAnswersItsFormTakes() {
        val other = AttributeSchema.parse(
            fields(
                """[{"slug":"kind","name":"Kind","config":{"type":"select","options":[{"value":"new","label":"New"}]}},
                    {"slug":"age","name":"Age","config":{"type":"string"}},
                    {"slug":"note","name":"Note","config":{"type":"string"}}]""",
            ),
        )
        val kept = other.retain(
            mapOf(
                "kind" to choice("used"),
                "age" to AttributeValue.Number(3.0),
                "note" to AttributeValue.Text("abc"),
                "boxed" to AttributeValue.Flag(true),
                "colour" to choice(),
            ),
        )
        assertEquals(mapOf<String, AttributeValue>("note" to AttributeValue.Text("abc")), kept.kept)
        assertEquals(3, kept.dropped)
    }

    @Test
    fun aKindThatCannotBeDrawnKeepsItsStoredAnswerAndBlocksOnlyWhenOwed() {
        val schema = AttributeSchema.parse(
            fields("""[{"slug":"made","name":"Made","mandatory":true,"config":{"type":"date"}},{"slug":"seen","name":"Seen","config":{"type":"date"}}]"""),
        )
        assertEquals(listOf(AttributeIssue("made", AttributeProblem.Unsupported)), schema.check(emptyMap()))
        val stored = AttributeSchema.answers(mapOf("made" to fields("""[{"type":"date","value":"2026-01-02"}]""").single()))
        assertIs<AttributeValue.Opaque>(stored.getValue("made"))
        assertEquals(emptyList(), schema.check(stored))
        assertEquals("""{"type":"date","value":"2026-01-02"}""", schema.toWire(stored).getValue("made").toString())
        assertNull(schema.field("nowhere"))
    }

    @Test
    fun aFieldWithoutAControlKeepsWhateverTheListingHolds() {
        // A number checked against a vocabulary and a list whose rules cannot be read have no control here,
        // though their answers are of kinds this library knows.
        val schema = AttributeSchema.parse(
            fields(
                """[{"slug":"year","name":"Year","mandatory":true,"config":{"type":"int","optionsRef":{"vocabulary":"years"}}},
                    {"slug":"trim","name":"Trim","config":{"type":"select","options":[{"value":"a","label":"A"}]},"rules":[{"effect":"sparkle"}]},
                    {"slug":"note","name":"Note","config":{"type":"string","maxLength":3}}]""",
            ),
        )
        assertEquals(AttributeKind.Unsupported("int"), schema.field("year")?.kind)
        assertEquals(AttributeKind.Unsupported("select"), schema.field("trim")?.kind)
        val wire = mapOf(
            "year" to fields("""[{"type":"int","value":2019,"source":"import"}]""").single(),
            "trim" to fields("""[{"type":"select","value":["zz"]}]""").single(),
            "note" to fields("""[{"type":"string","value":"far too long"}]""").single(),
        )
        val typed = AttributeSchema.answers(wire)
        assertIs<AttributeValue.Number>(typed.getValue("year"))
        // Nothing of theirs is dropped, refused or owed; a field with a control is judged as ever.
        val kept = schema.retain(typed, wire)
        assertEquals(setOf("year", "trim") to 1, kept.kept.keys to kept.dropped)
        assertEquals(emptyList(), schema.check(kept.kept))
        // They go back exactly as the listing holds them, a key this library does not know included.
        assertEquals(AttributeValue.Opaque(wire.getValue("year")), kept.kept.getValue("year"))
        assertEquals(wire - "note", schema.toWire(kept.kept))
        // What the listing does not hold under this form is nobody's here: it could be neither judged nor taken back.
        val moved = schema.retain(typed)
        assertEquals(emptySet<String>() to 3, moved.kept.keys to moved.dropped)
        assertEquals(listOf(AttributeIssue("year", AttributeProblem.Unsupported)), schema.check(emptyMap()))
    }

    @Test
    fun anAnswerGoesToAnotherFormOnlyInTheTypeThatFormAsks() {
        // The same slug in every pair of types: whatever is kept crosses the wire as the type of its new field.
        val types = listOf("string", "int", "float", "bool", "date")
        val values = listOf(AttributeValue.Text("spring"), AttributeValue.Number(3.0), AttributeValue.Number(3000000000.0), AttributeValue.Number(2.5), AttributeValue.Flag(true), choice("new"))
        for (type in types) for (ruled in listOf(false, true)) {
            val rules = if (ruled) ""","rules":[{"effect":"sparkle"}]""" else ""
            val form = AttributeSchema.parse(fields("""[{"slug":"made","name":"Made","config":{"type":"$type"}$rules}]"""))
            for (value in values) {
                val kept = form.retain(mapOf("made" to value))
                val expected = !ruled && when (type) {
                    "string" -> value is AttributeValue.Text
                    "int" -> value == AttributeValue.Number(3.0)
                    "float" -> value is AttributeValue.Number
                    "bool" -> value is AttributeValue.Flag
                    else -> false
                }
                assertEquals(expected to if (expected) 0 else 1, ("made" in kept.kept) to kept.dropped, "$value as $type, ruled $ruled")
                for (wire in form.toWire(kept.kept).values + form.toWire(mapOf("made" to value)).values) {
                    stapel.wire.WireJson.decodeFromJsonElement(stapel.listings.api.model.FeatureDto.serializer(), wire)
                }
            }
        }
        // An answer kept unread is read again by a form that has a control for it.
        val year = fields("""[{"type":"int","value":2019}]""").single()
        val plain = AttributeSchema.parse(fields("""[{"slug":"made","name":"Made","config":{"type":"int"}}]"""))
        assertEquals(mapOf<String, AttributeValue>("made" to AttributeValue.Number(2019.0)), plain.retain(mapOf("made" to AttributeValue.Opaque(year))).kept)
    }

    @Test
    fun tiesAreRoundedAsTheServerRoundsThem() {
        val table = listOf(
            Triple(1.115, 2, 1.11), Triple(111.5 * 0.01, 2, 1.11), Triple(2.675, 2, 2.67), Triple(0.125, 2, 0.12), Triple(0.375, 2, 0.38), Triple(1.005, 2, 1.0), Triple(0.499, 2, 0.5),
            Triple(-1.115, 2, -1.11), Triple(0.5, 0, 0.0), Triple(1.5, 0, 2.0), Triple(2.5, 0, 2.0), Triple(1e300, 2, 1e300), Triple(12345678.905, 2, 12345678.9), Triple(0.0005, 3, 0.001), Triple(5e-10, 9, 1e-9),
        )
        for ((value, places, server) in table) assertEquals(server, value.rounded(places), "$value to $places")
    }

    @Test
    fun aBoundIsNamedAsANumberTheFieldItselfTakes() {
        for (unit in listOf("mm", "cm", "in", "ft", "yd", "mi")) for (bound in listOf(0.5, 1.11, 3.0, 1234.5)) for (precision in listOf(2, 3)) for ((side, amount) in listOf("min" to 0.0, "max" to 1e9)) {
            val form = AttributeSchema.parse(fields("""[{"slug":"l","name":"L","config":{"type":"convertible_unit","unitType":"length","unit_i":"$unit","$side":$bound,"precision":$precision}}]"""))
            val named = form.check(mapOf("l" to AttributeValue.Measure(amount, unit))).single().bound ?: error("no bound")
            assertEquals(emptyList(), form.check(mapOf("l" to AttributeValue.Measure(named, unit))), "$side $bound m as $named $unit, $precision places")
        }
    }

    @Test
    fun aLimitReplacesOnlyABoundTheFieldHas() {
        fun state(bounds: String) = AttributeSchema.parse(
            fields("""[{"slug":"on","name":"On","config":{"type":"bool"}},{"slug":"age","name":"Age","config":{"type":"int"$bounds},"rules":[{"effect":"limit","min":5,"max":9,"when":{"any":[{"feature":"on","op":"in","values":["true"]}]}}]}]"""),
        ).states(mapOf("on" to AttributeValue.Flag(true))).getValue("age").let { it.min to it.max }
        assertEquals(null to null, state(""))
        assertEquals(5.0 to null, state(""","min":1"""))
        assertEquals(null to 9.0, state(""","max":30"""))
        assertEquals(5.0 to 9.0, state(""","min":1,"max":30"""))
    }

    @Test
    fun serverVerdictsMapToProblems() {
        assertEquals(AttributeProblem.Missing, AttributeProblem.of("mandatory_missing"))
        assertEquals(AttributeProblem.Above, AttributeProblem.of("above_maximum"))
        assertEquals(AttributeProblem.NotAnOption, AttributeProblem.of("not_in_options"))
        assertEquals(AttributeProblem.Refused, AttributeProblem.of("something_new"))
        assertEquals(AttributeProblem.Refused, AttributeProblem.of(null))
    }
}
