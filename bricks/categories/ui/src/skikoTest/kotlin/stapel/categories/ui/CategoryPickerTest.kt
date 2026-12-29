package stapel.categories.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.categories.StapelCategories
import stapel.categories.api.CategoriesApiClient
import stapel.categories.api.model.CategoryVirtualChild
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import stapel.categories.api.model.Category as CategoryDto

/** The picker over the catalogue of a scripted server. */
@OptIn(ExperimentalTestApi::class)
class CategoryPickerTest {
    private fun row(id: Int, name: String, parent: Int? = null, children: List<Int> = emptyList()) = CategoryDto(
        id = id, name = name, slug = "c$id", catalogIcon = "", carouselIcon = null, carouselEnabled = false, active = true,
        childrenAs = null, childrenAxisLabel = "", childrenAxisTag = "", childrenExpandBy = "", childrenPks = children,
        childrenCount = children.size, features = emptyList(), translatable = false, tnParent = parent, tnPriority = 0,
        tnAncestorsPks = parent?.toString().orEmpty(), tnChildrenPks = children.joinToString(","), revision = 1, deleted = false,
    )

    private val transport = FakeApiTransport()
    private val picked = mutableListOf<Pair<String, String>>()
    private var held by mutableStateOf<String?>(null)

    private fun ComposeUiTest.show() = setContent {
        val scope = rememberCoroutineScope()
        val categories = remember { StapelCategories(CategoriesApiClient(transport), StapelCache(StapelCacheConfig(json = WireJson, scope = scope, clock = Clock.System))) }
        val strings = remember { StapelStrings { initialLocale = "en"; register(CoreUiBundle); register(CategoriesUiBundle) } }
        val layout = stapelLayout(StapelDefaultTokens, 360.dp, input = StapelInput.Touch, platformTouchFloor = 48.dp)
        StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout) {
            Box(Modifier.size(360.dp, 720.dp)) { CategoryPicker(categories.catalog, held, held?.let { "Held" }, { id, label -> picked += id to label }) }
        }
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.shows(text: String) = onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.tap(tag: String) {
        waitUntil(timeoutMillis = 5_000) { exists(tag) }
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    @Test
    fun aCategoryWithSubcategoriesOpensThemAndOneWithoutIsPicked() = runComposeUiTest {
        transport.on("categories_api_v1_categories_roots_list") { FakeAnswer.Value(listOf(row(1, "Home", children = listOf(10, 11)), row(2, "Sport"))) }
        transport.on("categories_api_v1_categories_children_list") {
            FakeAnswer.Value(listOf(row(10, "Lamps", parent = 1), row(11, "Desks", parent = 1), CategoryVirtualChild(name = "Used", value = "used", virtual = true, filter = mapOf("condition" to "used"))))
        }
        show()
        tap(CategoriesTestTags.pickerRow("c1"))
        assertTrue(picked.isEmpty(), "a category with subcategories is opened, not picked")
        waitUntil(timeoutMillis = 5_000) { exists(CategoriesTestTags.pickerRow("c10")) }
        // A value a category is browsed by is no category.
        assertFalse(shows("Used"))
        assertTrue(exists(CategoriesTestTags.pickerStep("c1")))
        tap(CategoriesTestTags.pickerRow("c11"))
        assertEquals(listOf("11" to "Home / Desks"), picked)
        tap(CategoriesTestTags.PICKER_TOP)
        tap(CategoriesTestTags.pickerRow("c2"))
        assertEquals("2" to "Sport", picked.last())
        assertFalse(exists(CategoriesTestTags.PICKED))
        held = "2"
        waitForIdle()
        assertTrue(shows("Chosen: Held"))
    }

    @Test
    fun aLevelThatCouldNotBeReadIsReadAgainWhenAsked() = runComposeUiTest {
        var fail = true
        transport.on("categories_api_v1_categories_roots_list") {
            if (fail) FakeAnswer.Failure(stapel.result.TransportFailure.Offline("test")) else FakeAnswer.Value(listOf(row(2, "Sport")))
        }
        show()
        waitUntil(timeoutMillis = 5_000) { exists(CategoriesTestTags.ERROR) }
        fail = false
        onNode(hasText("Try again")).performClick()
        waitUntil(timeoutMillis = 5_000) { exists(CategoriesTestTags.pickerRow("c2")) }
    }
}
