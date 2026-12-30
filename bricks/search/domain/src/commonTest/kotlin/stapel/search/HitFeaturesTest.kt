package stapel.search

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.search.model.SearchHit
import kotlin.test.Test
import kotlin.test.assertEquals

class HitFeaturesTest {
    @Test
    fun aFeatureIsWrittenAsTheServerSaysItStandsAlone() {
        fun feature(vararg fields: Pair<String, String>) = JsonObject(fields.associate { it.first to JsonPrimitive(it.second) })
        val hit = SearchHit(
            "1",
            JsonObject(
                mapOf(
                    "features_title" to JsonArray(
                        listOf(
                            feature("slug" to "run", "name" to "Mileage", "label" to "154 000", "unit" to "km", "presentation" to "value_unit"),
                            feature("slug" to "floor", "name" to "Floor:", "label" to "3", "presentation" to "name_value"),
                            feature("slug" to "colour", "name" to "Colour", "label" to "Grey", "presentation" to "value"),
                            feature("slug" to "bare", "name" to "Bare"),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(listOf("154 000\u00A0km", "Floor: 3", "Grey", null), hit.titleFeatures.map { it.value })
    }
}
