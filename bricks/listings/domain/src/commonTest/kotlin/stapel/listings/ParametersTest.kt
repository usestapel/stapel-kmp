package stapel.listings

import kotlinx.serialization.json.jsonArray
import stapel.listings.internal.fixed
import stapel.listings.internal.parameters
import stapel.listings.model.ListingCard
import stapel.listings.model.ListingParameter
import stapel.listings.model.ListingPrice
import stapel.listings.model.ListingText
import stapel.listings.model.ParameterValue
import stapel.listings.model.listingId
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Instant

class ParametersTest {
    private fun read(json: String): List<ListingParameter> = parameters(WireJson.parseToJsonElement("[$json]").jsonArray)

    private fun one(json: String): ParameterValue = read(json).single().value

    private fun number(json: String): ParameterValue.Number = assertIs(one(json))

    @Test
    fun anAbsentTranslateFlagMeansEverythingIsAKey() {
        fun row(flag: String) = """{"slug":"c","type":"select","name":"n","value":["a"],"labels":["l"]$flag}"""
        fun keys(flag: String) = read(row(flag)).single().let { it.name!!.isKey to assertIs<ParameterValue.Words>(it.value).words.single().isKey }
        assertEquals(true to true, keys(""))
        assertEquals(true to true, keys(""","translate":null"""))
        assertEquals(true to true, keys(""","translate":"all""""))
        assertEquals(true to false, keys(""","translate":"title""""))
        assertEquals(false to false, keys(""","translate":"none""""))
    }

    @Test
    fun parametersStandInTheCataloguesOrderAndUnreadableRowsAreLeftOut() {
        val rows = read(
            """{"slug":"b","type":"string","value":"x","order":2},{"slug":"a","type":"string","value":"y","order":1},
                {"slug":"c","type":"hologram","value":"z"},{"type":"string","value":"no slug"},{"slug":"d","type":"string","value":""},7""",
        )
        assertEquals(listOf("a", "b"), rows.map { it.slug })
    }

    @Test
    fun aTypedTextAndAVocabularysWordsAreNeverKeys() {
        assertEquals(ListingText("Oak", false), assertIs<ParameterValue.Words>(one("""{"slug":"a","type":"string","value":"Oak"}""")).words.single())
        val make = assertIs<ParameterValue.Words>(one("""{"slug":"a","type":"ref_select","value":["m1"],"labels":["Acorn"]}"""))
        assertEquals(listOf(ListingText("Acorn", false)), make.words)
        val path = assertIs<ParameterValue.Words>(one("""{"slug":"a","type":"ref_hierarchical_select","value":["m1","s2"],"labels":["Acorn","Two"]}"""))
        assertEquals(true, path.path)
        assertEquals(listOf("Acorn", "Two"), path.words.map { it.text })
    }

    @Test
    fun labelsThatDoNotLineUpAreNotGuessed() {
        val words = assertIs<ParameterValue.Words>(one("""{"slug":"a","type":"select","value":["x","y"],"labels":["Only one"]}""")).words
        assertEquals(listOf(ListingText("x", false), ListingText("y", false)), words)
    }

    @Test
    fun numbersAreCutToTheirPrecisionAndAYearIsNotGrouped() {
        assertEquals(ParameterValue.Number("2024", grouped = false), number("""{"slug":"y","type":"int","value":2024,"precision":1}"""))
        assertEquals(true, number("""{"slug":"y","type":"int","value":10000}""").grouped)
        val km = number("""{"slug":"y","type":"int","value":950,"postfix":"unit.km"}""")
        assertEquals(ParameterValue.Number("950", true, unit = ListingText("unit.km", true)), km)
        assertEquals("2.50", number("""{"slug":"y","type":"float","value":2.5}""").amount)
        assertEquals("2.5", number("""{"slug":"y","type":"float","value":2.46,"precision":1}""").amount)
    }

    @Test
    fun fromAThousandUpTheLargerUnitIsUsed() {
        fun grams(value: Int) = number("""{"slug":"w","type":"int","value":$value,"postfix":"g","postfix1000":"kg","translate":"none"}""")
        assertEquals("999" to "g", grams(999).let { it.amount to it.unit?.text })
        assertEquals("1" to "kg", grams(1000).let { it.amount to it.unit?.text })
        assertEquals("1.5" to "kg", grams(1500).let { it.amount to it.unit?.text })
    }

    @Test
    fun aMeasureIsShownInTheUnitOfTheCategoryNotTheOneItIsStoredIn() {
        val length = number("""{"slug":"l","type":"convertible_unit","value":1.8,"unitType":"length","unit_m":"cm","unit_i":"in"}""")
        assertEquals("180", length.amount)
        assertEquals(ListingText("feature.unit.cm", true, fallback = "cm"), length.unit)
        val warm = number("""{"slug":"l","type":"convertible_unit","value":20,"unitType":"temperature","unit_i":"f"}""")
        assertEquals("68" to "°F", warm.amount to warm.unit?.fallback)
        val plain = number("""{"slug":"l","type":"convertible_unit","value":12.345,"unitType":"area"}""")
        assertEquals("12.35" to "m²", plain.amount to plain.unit?.fallback)
    }

    @Test
    fun aWithheldParameterSaysOnlyThatItWasFilledIn() {
        assertEquals(ParameterValue.Withheld, one("""{"slug":"v","redacted":true,"present":true,"name":"Serial","value":"SECRET"}"""))
        assertEquals(emptyList(), read("""{"slug":"v","redacted":true,"present":false,"name":"Serial"}"""))
    }

    @Test
    fun theOtherKindsAreRead() {
        assertEquals(ParameterValue.Flag(false, ListingText("no.key", true)), one("""{"slug":"b","type":"bool","value":false,"trueLabel":"yes.key","falseLabel":"no.key"}"""))
        assertEquals(ParameterValue.Day(Instant.fromEpochSeconds(86_400)), one("""{"slug":"d","type":"date","value":86400}"""))
        assertEquals(ParameterValue.Colour(ListingText("Sky", false), "#00AAFF"), one("""{"slug":"h","type":"hex_color","simple":"blue","hex":"#00AAFF","label":"Sky","translate":"none"}"""))
        assertEquals(ParameterValue.Colour(ListingText("blue", false)), one("""{"slug":"h","type":"hex_color","simple":"blue","hex":"not a colour"}"""))
        assertEquals(ParameterValue.Heading, one("""{"slug":"s","type":"header","name":"Size","style":"l"}"""))
        val group = assertIs<ParameterValue.Group>(
            one("""{"slug":"g","type":"group","value":[{"off":{"type":"int","value":10,"order":1},"from":{"type":"int","value":5,"order":0}},{}]}"""),
        )
        assertEquals(listOf(listOf("from", "off")), group.rows.map { row -> row.map { it.slug } })
    }

    @Test
    fun fixedNeverWritesAnExponentOrANegativeZero() {
        assertEquals("0.000001", fixed(0.000001, 6))
        assertEquals("12000000", fixed(12_000_000.0, 0))
        assertEquals("0.00", fixed(-0.001, 2))
        assertEquals("-3.10", fixed(-3.1, 2))
    }

    @Test
    fun aHostsRowBecomesACardWithoutInventingAnything() {
        val card = ListingCard.of(id = "31", title = " Lamp ", price = "12.50", currency = "EUR", photo = "", place = " ", favourite = null)
        assertEquals(ListingCard(31, "Lamp", ListingPrice("12.50", "EUR")), card)
        assertNull(ListingCard.of(id = "31", price = "on request")?.price, "a text is not an amount")
        assertNull(ListingCard.of(id = "abc"))
        assertEquals(listOf(null, null, null, null, 42), listOf("", "-1", "0", "99999999999", "42").map(::listingId))
    }
}
