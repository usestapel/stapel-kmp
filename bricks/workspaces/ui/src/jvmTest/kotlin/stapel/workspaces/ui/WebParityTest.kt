package stapel.workspaces.ui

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

    private val contribution = workspacesNavContribution("0.0.0-test", page = {}, switcher = {})

    private fun entries(manifest: String) = Json.parseToJsonElement(manifest).jsonObject.getValue("entries").jsonArray
        .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }

    @Test
    fun whatThisLibraryContributesEqualsTheWebPair() {
        val web = entries(fixture("nav-manifest.json"))
        val mobile = entries(contribution.manifest.toJson())
        // The administration screens are the web pair's only.
        assertEquals(setOf("workspaces.settings", "workspaces.members", "workspaces.invitations", "workspaces.audit", "workspaces.invite"), web.keys - mobile.keys)
        for ((id, entry) in mobile) {
            for (field in listOf("labelKey", "route", "placement", "slot", "menuVisibleDefault", "requiresAuth", "order", "surface")) {
                assertEquals(web.getValue(id).jsonObject[field], entry.jsonObject[field], "$id.$field")
            }
        }
    }

    @Test
    fun theCopyUsesTheWebKeyNamesAndIsCompleteInBothLocales() {
        val web = Json.parseToJsonElement(fixture("i18n-keys.json")).jsonArray.map { it.jsonPrimitive.content }.toSet()
        val ours = WorkspacesUiBundle.locales.getValue("en")().keys
            .map { k -> k.substringBeforeLast('.').takeIf { k.substringAfterLast('.') in setOf("one", "other") } ?: k }.toSet()
        assertEquals(emptySet(), ours.filterNot { it.startsWith("workspaces.ui.") }.toSet() - web, "shared keys the web pair does not have")
        assertEquals(emptyList(), WorkspacesUiBundle.audit())
    }
}
