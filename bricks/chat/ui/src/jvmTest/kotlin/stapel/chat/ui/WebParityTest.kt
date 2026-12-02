package stapel.chat.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.navigation.toJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Holds this library to the web pair: nav id/path/placement and i18n key names (fixtures in `src/jvmTest/resources/web`). */
class WebParityTest {
    private fun fixture(name: String) = File("src/jvmTest/resources/web/$name").readText()

    @Test
    fun theWebDestinationExistsWithTheSameFields() {
        val web = Json.parseToJsonElement(fixture("nav-manifest.json")).jsonObject.getValue("entries").jsonArray
            .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }
        val mobile = Json.parseToJsonElement(chatNavContribution("0.0.0-test") {}.manifest.toJson()).jsonObject.getValue("entries").jsonArray
            .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(web.keys, mobile.keys)
        for ((id, entry) in mobile) {
            val m = entry.jsonObject
            val w = web.getValue(id).jsonObject
            for (field in listOf("labelKey", "route", "placement", "menuVisibleDefault", "requiresAuth", "order", "surface")) {
                assertEquals(w[field], m[field], "$id.$field")
            }
        }
    }

    @Test
    fun theSharedCopyUsesTheWebKeyNamesAndMobileCopyLivesUnderChatUi() {
        val web = Json.parseToJsonElement(fixture("i18n-keys.json")).jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(emptySet(), ChatSharedKeys - web, "shared keys the web pair does not have")
        assertTrue(ChatUiMobileOnlyKeys.all { it.startsWith("chat.ui.") }, "mobile-only copy lives under chat.ui.*")
        assertEquals(emptySet(), ChatUiMobileOnlyKeys.intersect(web))
    }
}
