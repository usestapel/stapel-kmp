package stapel.gdpr.ui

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

    private fun entries(manifest: String) = Json.parseToJsonElement(manifest).jsonObject.getValue("entries").jsonArray
        .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }

    @Test
    fun whatThisLibraryContributesEqualsTheWebPair() {
        val web = entries(fixture("nav-manifest.json"))
        val mobile = entries(gdprNavContribution("0.0.0-test") {}.manifest.toJson())
        // Requests of people without an account and the administration are the web pair's only.
        assertEquals(setOf("public.privacy-request", "admin.privacy"), web.keys - mobile.keys)
        for ((id, entry) in mobile) {
            for (field in listOf("labelKey", "route", "placement", "menuVisibleDefault", "requiresAuth", "order", "surface")) {
                assertEquals(web.getValue(id).jsonObject[field], entry.jsonObject[field], "$id.$field")
            }
        }
    }

    @Test
    fun theCopyUsesTheWebKeyNamesAndIsCompleteInBothLocales() {
        val web = Json.parseToJsonElement(fixture("i18n-keys.json")).jsonArray.map { it.jsonPrimitive.content }.toSet()
        val ours = GdprUiBundle.locales.getValue("en")().keys
        assertEquals(emptySet(), ours.filterNot { it.startsWith("gdpr.ui.") }.toSet() - web, "shared keys the web pair does not have")
        assertEquals(emptyList(), GdprUiBundle.audit())
    }
}
