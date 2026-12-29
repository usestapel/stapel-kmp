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

    private val contribution = listingsNavContribution("0.0.0-test", {}, {}, {}, {})

    @Test
    fun everyDestinationHasTheWebsFieldsAndNoneIsMissing() {
        val web = Json.parseToJsonElement(fixture("nav-manifest.json")).jsonObject.getValue("entries").jsonArray
            .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }
        val mobile = Json.parseToJsonElement(contribution.manifest.toJson()).jsonObject.getValue("entries").jsonArray
            .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(emptySet(), web.keys - mobile.keys)
        assertEquals(emptySet(), mobile.keys - web.keys)
        for ((id, entry) in mobile) {
            for (field in listOf("labelKey", "shortLabelKey", "route", "placement", "menuVisibleDefault", "requiresAuth", "order", "surface")) {
                assertEquals(web.getValue(id).jsonObject[field], entry.jsonObject[field], "$id.$field")
            }
        }
    }

    @Test
    fun anAppNobodySellsInRegistersNoSellerDestination() {
        val ids = Json.parseToJsonElement(listingsNavContribution("0.0.0-test", {}, {}).manifest.toJson()).jsonObject.getValue("entries").jsonArray
            .map { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(listOf("listings.detail", "listings.favorites"), ids)
    }

    @Test
    fun theCopyUsesTheWebKeyNamesAndIsCompleteInBothLocales() {
        val web = Json.parseToJsonElement(fixture("i18n-keys.json")).jsonArray.map { it.jsonPrimitive.content }.toSet()
        val ours = ListingsUiBundle.locales.getValue("en")().keys
        // The web takes dates and yes/no from the browser and the parameter engine, and has no report button.
        val own = setOf("listings.date.full", "listings.detail.yes", "listings.detail.no", "listings.detail.withheld", "listings.detail.out_of_stock", "listings.detail.report") +
            ListingsStrings.Months.map { it.key }
        // The web writes a listing in one form and leaves the steps, the photo tiles and the assistant's notices to its host.
        val seller = SELLER_EN.keys.filterTo(HashSet()) {
            it.startsWith("listings.compose.step") || it.startsWith("listings.compose.photo.") || it.startsWith("listings.compose.photos_") || it.startsWith("listings.compose.assist.") ||
                it.startsWith("listings.compose.problem.") || it in setOf(
                    "listings.compose.next", "listings.compose.no_price", "listings.compose.choose", "listings.compose.contacts", "listings.compose.live_note",
                    "listings.compose.save_failed", "listings.compose.sign_in_hint", "listings.compose.blocked.photos_failed", "listings.mine.actions", "listings.mine.sign_in_hint",
                )
        }
        assertEquals(own + seller, ours - web)
        assertEquals(emptyList(), ListingsUiBundle.audit())
    }
}
