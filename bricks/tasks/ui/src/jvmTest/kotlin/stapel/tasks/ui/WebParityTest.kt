package stapel.tasks.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import stapel.i18n.audit
import stapel.navigation.toJson
import stapel.result.ErrorCode
import stapel.result.text.LocaleTag
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Holds this library to the web pair: nav ids/paths/placement and i18n key names (fixtures in `src/jvmTest/resources/web`). */
class WebParityTest {
    private fun fixture(name: String) = File("src/jvmTest/resources/web/$name").readText()

    private val icons = mapOf("ProfileOutlined" to "profile", "AppstoreOutlined" to "apps")

    private val contribution = tasksNavContribution("0.0.0-test", {}, {})

    @Test
    fun everyWebDestinationExistsWithTheSameFields() {
        val web = Json.parseToJsonElement(fixture("nav-manifest.json")).jsonObject.getValue("entries").jsonArray
            .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }
        val mobile = Json.parseToJsonElement(contribution.manifest.toJson()).jsonObject.getValue("entries").jsonArray
            .associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(web.keys, mobile.keys)
        for ((id, entry) in mobile) {
            for (field in listOf("labelKey", "route", "placement", "menuVisibleDefault", "requiresAuth", "order", "surface")) {
                assertEquals(web.getValue(id).jsonObject[field], entry.jsonObject[field], "$id.$field")
            }
            // The web manifest names a component; the shared vocabulary has its own names.
            val icon = icons.getValue(web.getValue(id).jsonObject.getValue("icon").jsonPrimitive.content)
            assertEquals(icon, entry.jsonObject.getValue("icon").jsonPrimitive.content, "$id.icon")
        }
    }

    @Test
    fun theCopyUsesTheWebKeyNamesAndIsCompleteInBothLocales() {
        val web = Json.parseToJsonElement(fixture("i18n-keys.json")).jsonArray.map { it.jsonPrimitive.content }.toSet()
        val ours = TasksUiBundle.locales.getValue("en")().keys
        assertEquals(TasksUiStrings.keys, ours - web)
        assertEquals(emptyList(), TasksUiBundle.audit())
    }

    @Test
    fun everyErrorOfTheContractHasBothLanguagesWithTheSameParameters() {
        val params = Regex("""\{(\w+)\}""")
        val contract = Json.parseToJsonElement(File("../../../contracts/tasks/errors.json").readText()).jsonArray
        assertEquals(contract.size, TasksErrorTextsRu.codes.size)
        for (entry in contract) {
            val code = ErrorCode(entry.jsonObject.getValue("code").jsonPrimitive.content)
            val texts = listOf("en", "ru").map { locale -> tasksErrorCatalogs().firstNotNullOfOrNull { it.template(code, LocaleTag(locale)) } }
            assertEquals(2, texts.filterNotNull().size, code.value)
            assertEquals(1, texts.map { text -> params.findAll(text!!).map { it.value }.toSet() }.distinct().size, code.value)
        }
    }
}
