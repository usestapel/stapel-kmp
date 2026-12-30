package stapel.search.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.i18n.audit
import stapel.navigation.toJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Holds this library to the web pair: nav ids/paths/placement and i18n key names (fixtures in `src/jvmTest/resources/web`). */
class WebParityTest {
    private fun fixture(name: String) = File("src/jvmTest/resources/web/$name").readText()

    private val contribution = searchNavContribution("0.0.0-test") {}

    @Test
    fun everyDestinationHasTheWebsFieldsAndOnlyTheRankingPageIsMissing() {
        val web = Json.parseToJsonElement(fixture("nav-manifest.json")).jsonObject.getValue("entries").jsonArray
            .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }
        val mobile = Json.parseToJsonElement(contribution.manifest.toJson()).jsonObject.getValue("entries").jsonArray
            .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(setOf("search.ranking"), web.keys - mobile.keys)
        assertEquals(emptySet(), mobile.keys - web.keys)
        for ((id, entry) in mobile) {
            for (field in listOf("labelKey", "route", "placement", "menuVisibleDefault", "requiresAuth", "order", "surface")) {
                assertEquals(web.getValue(id).jsonObject[field], entry.jsonObject[field], "$id.$field")
            }
        }
    }

    @Test
    fun theCopyUsesTheWebKeyNamesAndIsCompleteInBothLocales() {
        val web = Json.parseToJsonElement(fixture("i18n-keys.json")).jsonArray.map { it.jsonPrimitive.content }.toSet()
        val ours = SearchUiBundle.locales.getValue("en")().keys
        // The web types over its results and picks a place on a map: the page to type on, the steps through the categories, the heading over the results, the
        // advice under none and the choice of a place by name are this library's.
        val own = listOf("everything", "reset_all").map { "search.results.$it" } +
            listOf("recent", "recent_clear", "text", "text_in", "text_everywhere").map { "search.start.$it" } +
            listOf("loosen", "around", "typo", "clear_text").map { "search.empty.$it" } + "search.geo.around" + "search.filters.show_none" +
            listOf("search.decimal_point", "search.section", "search.section.all", "search.section.found", "search.section.where") +
            listOf("title", "dismiss", "field", "apply", "choose", "here", "locating", "denied", "switched_off", "timed_out", "no_city", "nothing", "radius").map { "search.place.$it" }
        assertEquals(own.toSet(), ours - web)
        assertEquals(emptyList(), SearchUiBundle.audit())
    }
}
