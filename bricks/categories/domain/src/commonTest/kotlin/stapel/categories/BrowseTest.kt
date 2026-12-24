package stapel.categories

import stapel.categories.catalog.BrowseStage
import stapel.categories.catalog.ChildControl
import stapel.categories.catalog.browseEntries
import stapel.categories.catalog.browsePath
import stapel.categories.catalog.browseStage
import stapel.categories.catalog.childControl
import stapel.categories.catalog.parseTreenodeIds
import stapel.categories.internal.toEntries
import stapel.categories.internal.visible
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.ChildrenPresentation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BrowseTest {
    private fun category(id: Int, parent: Int? = null, children: Int = 0, childrenAs: ChildrenPresentation? = null, expandBy: String? = null): Category = Category(
        id = id, name = "C$id", nameIsKey = false, slug = "c$id", parentId = parent, ancestorIds = listOfNotNull(parent),
        childIds = List(children) { id * 10 + it }, childrenAs = childrenAs, expandBy = expandBy,
    )

    private fun entry(category: Category): CategoryEntry = CategoryEntry.Row(category)

    @Test
    fun onlyARootWithChildrenOpensASecondLevelOfTiles() {
        assertEquals(BrowseStage.Tiles, browseStage(category(1, children = 2)))
        assertEquals(BrowseStage.Feed, browseStage(category(1)))
        assertEquals(BrowseStage.Feed, browseStage(category(2, parent = 1, children = 2)))
    }

    @Test
    fun anExpandedCategoryIsAFeedWithASegmentedChoiceAlthoughTheServerCountsNoChildren() {
        val expanded = category(1, expandBy = "condition")
        assertTrue(expanded.hasChildren)
        assertEquals(BrowseStage.Feed, browseStage(expanded))
        assertEquals(ChildControl.Segmented, childControl(expanded))
        val alone = listOf(entry(category(2, parent = 1, expandBy = "condition")))
        assertEquals(alone, browseEntries(alone) { emptyList() }, "values filter their own category, so its level is never skipped")
    }

    @Test
    fun thePathLeavesOutTheLevelsBrowsingSkips() {
        val root = category(1, children = 1)
        val wrapper = category(2, parent = 1, children = 2)
        val leaf = category(20, parent = 2)
        assertEquals(listOf(root, leaf), browsePath(listOf(root, wrapper, leaf)))
        assertEquals(listOf(root, wrapper), browsePath(listOf(root, wrapper)), "the page itself always stays")
        val wide = category(1, children = 2)
        assertEquals(listOf(wide, wrapper, leaf), browsePath(listOf(wide, wrapper, leaf)))
        val level = category(2, parent = 1, children = 2, childrenAs = ChildrenPresentation.Transparent)
        assertEquals(listOf(wide, leaf), browsePath(listOf(wide, level, leaf)))
    }

    @Test
    fun aPointerBesideTheOnlySubcategoryKeepsItOnThePath() {
        val root = category(1, children = 1)
        val sub = category(2, parent = 1, children = 2)
        val leaf = category(20, parent = 2)
        assertEquals(listOf(root, sub, leaf), browsePath(listOf(root, sub, leaf), mapOf(root.id to 2)))
    }

    @Test
    fun aTransparentLevelTakesItsParentsStage() {
        val level = category(2, parent = 1, children = 2, childrenAs = ChildrenPresentation.Transparent)
        assertEquals(BrowseStage.Tiles, browseStage(level, category(1, children = 1)))
        assertEquals(BrowseStage.Feed, browseStage(level))
    }

    @Test
    fun theControlFollowsThePresentation() {
        assertEquals(ChildControl.None, childControl(category(1)))
        assertEquals(ChildControl.List, childControl(category(1, children = 2)))
        assertEquals(ChildControl.Segmented, childControl(category(1, children = 2, childrenAs = ChildrenPresentation.Chips)))
        assertEquals(ChildControl.None, childControl(category(1, children = 2, childrenAs = ChildrenPresentation.Transparent)))
    }

    @Test
    fun aLoneWrapperIsReplacedByItsChildrenAndALoneLeafStays() {
        val wrapper = entry(category(2, parent = 1, children = 2))
        val inside = listOf(entry(category(20, parent = 2)), entry(category(21, parent = 2)))
        assertEquals(inside, browseEntries(listOf(wrapper)) { inside })
        val leaf = listOf(entry(category(3, parent = 1)))
        assertEquals(leaf, browseEntries(leaf) { inside })
    }

    @Test
    fun aTransparentSiblingIsReplacedInItsPlace() {
        val a = entry(category(2, parent = 1, children = 2))
        val level = entry(category(3, parent = 1, children = 1, childrenAs = ChildrenPresentation.Transparent))
        val b = entry(category(4, parent = 1))
        val inside = listOf(entry(category(30, parent = 3)))
        assertEquals(listOf(a) + inside + b, browseEntries(listOf(a, level, b)) { inside })
        assertEquals(listOf(a, level, b), browseEntries(listOf(a, level, b)) { null }, "an unread level keeps its own tile")
    }

    @Test
    fun aPointerIsNeverSkipped() {
        val pointer = listOf<CategoryEntry>(CategoryEntry.Link(category(7, parent = 99, children = 3, childrenAs = ChildrenPresentation.Transparent)))
        assertEquals(pointer, browseEntries(pointer) { emptyList() })
    }

    @Test
    fun deletedAndSwitchedOffRowsAreNotOffered() {
        val rows = listOf(row(1), row(2, active = false), row(3, deleted = true), row(4, active = null, deleted = null))
        assertEquals(listOf(1, 4), rows.visible().map { it.id })
    }

    @Test
    fun childrenKeepTheirKindAndOrder() {
        val entries = listOf(row(5, parent = 1), link(6), value("new")).toEntries()
        assertEquals(listOf("Category 5", "Category 6", "Value new"), entries.map { it.name })
        assertEquals(CategoryEntry.Value("Value new", "new", mapOf("condition" to "new")), entries[2])
    }

    @Test
    fun aNameIsAKeyUnlessTheRowOptedOut() {
        assertEquals(listOf(true, true, false), listOf(null, true, false).map { row(1, translatable = it) }.visible().map { it.nameIsKey })
        assertTrue(listOf(value("new")).toEntries().single().nameIsKey)
    }

    @Test
    fun theSearchPathRunsFromTheRoot() {
        assertEquals("1/12/120", Category(id = 120, name = "", nameIsKey = false, slug = "x", parentId = 12, ancestorIds = listOf(1, 12)).path)
        assertEquals(listOf(1, 12), parseTreenodeIds("1, 12,x,"))
    }
}
