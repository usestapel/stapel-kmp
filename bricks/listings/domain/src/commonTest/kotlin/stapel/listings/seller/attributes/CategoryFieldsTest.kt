package stapel.listings.seller.attributes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.categories.api.CategoriesApiClient
import stapel.categories.api.model.FeatureEffective
import stapel.categories.repo.CategoryRepository
import stapel.result.StapelResult
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.WireJson

/** The form of a category as the server describes it. */
private const val SERVED = """[
  {"id":1,"axis_role":null,"name":"features.kind","slug":"kind","mandatory":true,"translate":"all","group":"Basics",
   "config":{"type":"select","options":[{"value":"new","label":"options.new"},{"value":"used","label":"options.used"}],"maxSelected":1}},
  {"id":2,"axis_role":null,"name":"Maker","slug":"maker","translate":"none","description":"As on the label",
   "config":{"type":"select","translatable_options":false,"options":[{"value":"acme","label":"Acme"}],"minSelected":1}},
  {"id":3,"axis_role":null,"name":"features.age","slug":"age","translate":"all","config":{"type":"int","min":0,"max":50,"postfix":"units.years"},
   "rules":[{"effect":"limit","when":{"all":[{"feature":"kind","op":"in","values":["used"]}]},"min":1,"max":30}]},
  {"id":4,"axis_role":null,"name":"features.length","slug":"length","config":{"type":"convertible_unit","unitType":"length","unit_m":"cm","unit_i":"in","min":0.5,"max":3,"precision":3}},
  {"id":5,"axis_role":null,"name":"features.note","slug":"note","config":{"type":"string","minLength":2,"maxLength":40,"options":["a","b"],"allowCustom":false}},
  {"id":6,"axis_role":null,"name":"features.boxed","slug":"boxed","config":{"type":"bool","trueLabel":"labels.boxed","falseLabel":"labels.loose"}},
  {"id":7,"axis_role":null,"name":"features.year","slug":"year","config":{"type":"int","optionsRef":{"vocabulary":"years"}}},
  {"id":8,"axis_role":null,"name":"features.made","slug":"made","config":{"type":"date"}},
  {"id":9,"axis_role":null,"name":"features.about","slug":"about","config":{"type":"header"}}
]"""

/** What the categories library hands over is what this engine reads: nothing is lost between the two. */
class CategoryFieldsTest {
    @Test
    fun theFormTheCategoriesLibraryHandsOverIsReadWhole() = runTest {
        val fake = FakeApiTransport()
        val served = WireJson.decodeFromString(ListSerializer(FeatureEffective.serializer()), SERVED)
        fake.on("categories_api_v1_categories_features_list") { FakeAnswer.Value(served) }
        val cache = StapelCache(StapelCacheConfig(json = WireJson, scope = backgroundScope, clock = virtualTimeClock()))
        // The form of a category is read as somebody: the cache waits until it is told who.
        cache.setAccount("u1")
        val repository = CategoryRepository(CategoriesApiClient(fake), cache)
        val handed = assertIs<StapelResult.Ok<List<kotlinx.serialization.json.JsonObject>>>(repository.fields("12")).value
        val schema = AttributeSchema.parse(handed)
        assertEquals(listOf("kind", "maker", "age", "length", "note", "boxed", "year", "made", "about"), schema.fields.map { it.slug })

        // Names and help: translation keys unless the field says its words are not translated.
        val kind = schema.field("kind")!!
        assertEquals(Triple("features.kind", true, true), Triple(kind.name, kind.translatable, kind.mandatory))
        assertEquals("Basics", kind.group)
        val maker = schema.field("maker")!!
        assertEquals(Triple("Maker", false, "As on the label"), Triple(maker.name, maker.translatable, maker.help))

        // The labels of options are keys unless the field says they are words.
        val kinds = assertIs<AttributeKind.Choice>(kind.kind)
        assertEquals(listOf(AttributeOption("new", "options.new"), AttributeOption("used", "options.used")), kinds.options)
        assertEquals(Triple(true, true, 0), Triple(kinds.translatable, kinds.single, kinds.min))
        val makers = assertIs<AttributeKind.Choice>(maker.kind)
        assertEquals(Triple(false, false, 1), Triple(makers.translatable, makers.single, makers.min))

        val age = assertIs<AttributeKind.Number>(schema.field("age")?.kind)
        assertEquals(listOf<Any?>(true, 0.0, 50.0, "units.years"), listOf(age.whole, age.min, age.max, age.postfix))
        assertEquals(AttributeState(visible = true, min = 1.0, max = 30.0), schema.states(mapOf("kind" to AttributeValue.Choice(listOf("used")))).getValue("age"))

        assertEquals(AttributeKind.Measure(listOf("cm", "in"), 0.5, 3.0, "length", 3), schema.field("length")?.kind)
        assertEquals(AttributeKind.Text(minLength = 2, maxLength = 40, options = listOf("a", "b"), closed = true), schema.field("note")?.kind)
        assertEquals(AttributeKind.Flag("labels.boxed", "labels.loose"), schema.field("boxed")?.kind)
        // What this library cannot draw is still a field of the form, so that its answer is kept.
        assertEquals(AttributeKind.Unsupported("int"), schema.field("year")?.kind)
        assertEquals(AttributeKind.Unsupported("date"), schema.field("made")?.kind)
        assertEquals(AttributeKind.Caption, schema.field("about")?.kind)
        assertTrue(schema.check(mapOf("kind" to AttributeValue.Choice(listOf("new")), "maker" to AttributeValue.Choice(listOf("acme")))).isEmpty())
    }
}
