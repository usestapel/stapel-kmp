package stapel.listings.ui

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

    private val contribution = listingsNavContribution("0.0.0-test", {}, {})

    @Test
    fun everyDestinationHasTheWebsFieldsAndOnlyTheSellersPagesAreMissing() {
        val web = Json.parseToJsonElement(fixture("nav-manifest.json")).jsonObject.getValue("entries").jsonArray
            .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }
        val mobile = Json.parseToJsonElement(contribution.manifest.toJson()).jsonObject.getValue("entries").jsonArray
            .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(setOf("listings.compose", "listings.mine"), web.keys - mobile.keys)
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
        val ours = ListingsUiBundle.locales.getValue("en")().keys
        // The web takes dates and yes/no from the browser and the parameter engine, writes the views as a label with a
        // number, and has no report button, no folded parameters and no words over the reader's own listing.
        val own = setOf("listings.date.full", "listings.detail.yes", "listings.detail.no", "listings.detail.withheld", "listings.detail.out_of_stock", "listings.detail.report") +
            setOf("listings.date.short", "listings.date.today", "listings.date.yesterday", "listings.detail.specs_all", "listings.detail.mine") +
            setOf("listings.detail.view_count.one", "listings.detail.view_count.other") + ListingsStrings.Months.map { it.key }
        assertEquals(own, ours - web)
        assertEquals(emptyList(), ListingsUiBundle.audit())
    }
}
