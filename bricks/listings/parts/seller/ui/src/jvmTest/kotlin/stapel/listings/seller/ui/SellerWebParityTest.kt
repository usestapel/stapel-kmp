package stapel.listings.seller.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.i18n.audit
import stapel.navigation.toJson

/** Holds the seller's side to the web pair: nav ids/paths/placement and i18n key names (fixtures in `src/jvmTest/resources/web`). */
class SellerWebParityTest {
    private fun fixture(name: String) = Json.parseToJsonElement(File("src/jvmTest/resources/web/$name").readText())

    private fun entries(manifest: JsonElement) =
        manifest.jsonObject.getValue("entries").jsonArray.map { it.jsonObject }.associateBy { it.getValue("id").jsonPrimitive.content }

    @Test
    fun theSellersDestinationsHaveTheWebsFields() {
        val web = entries(fixture("nav-manifest.json"))
        val mobile = entries(Json.parseToJsonElement(listingsSellerNavContribution("0.0.0-test", {}, {}).manifest.toJson()))
        assertEquals(setOf("listings.compose", "listings.mine"), mobile.keys)
        for ((id, entry) in mobile) {
            for (field in listOf("labelKey", "shortLabelKey", "route", "placement", "menuVisibleDefault", "requiresAuth", "order", "surface")) {
                assertEquals(web.getValue(id)[field], entry[field], "$id.$field")
            }
        }
    }

    @Test
    fun theCopyUsesTheWebKeyNamesAndIsCompleteInBothLocales() {
        val web = fixture("i18n-keys.json").jsonArray.map { it.jsonPrimitive.content }.toSet()
        val ours = SellerUiBundle.locales.getValue("en")().keys
        // The web writes a listing in one form and leaves the steps, the photo tiles and the assistant's notices to its host.
        val own = ours.filterTo(HashSet()) {
            it.startsWith("listings.compose.step") || it.startsWith("listings.compose.photo.") || it.startsWith("listings.compose.photos_") || it.startsWith("listings.compose.assist.") ||
                it.startsWith("listings.compose.problem.") || it.startsWith("listings.compose.leave.") || it.startsWith("listings.compose.behind.") || it.startsWith("listings.compose.unreadable") || it.startsWith("listings.compose.terms.") || it in setOf(
                    "listings.compose.next", "listings.compose.no_price", "listings.compose.choose", "listings.compose.contacts", "listings.compose.live_note", "listings.compose.answers_dropped",
                    "listings.compose.save_failed", "listings.compose.sign_in_hint", "listings.compose.example", "listings.compose.clear_answer", "listings.compose.skip", "listings.compose.section_answered", "listings.compose.show_owed", "listings.compose.help_more", "listings.compose.help_less", "listings.compose.blocked.photos_failed", "listings.mine.actions", "listings.mine.sign_in_hint",
                )
        }
        assertEquals(own, ours - web)
        assertEquals(emptyList(), SellerUiBundle.audit())
    }
}
