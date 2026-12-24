@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.categories

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.categories.api.CategoriesKeys
import stapel.categories.api.model.ChildrenAs
import stapel.categories.catalog.BrowseStage
import stapel.categories.error.CategoriesErrorReason
import stapel.categories.model.CategoryEntry
import stapel.categories.model.CategoryShelf
import stapel.categories.presentation.CategoryIntent
import stapel.categories.presentation.CategoryPresenter
import stapel.categories.presentation.ShelfIntent
import stapel.categories.presentation.ShelfPresenter
import stapel.testing.FakeAnswer
import stapel.wire.KeyPattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresenterTest {
    @Test
    fun aShelfShowsTheVisibleCategoriesInTheServersOrder() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.ROOTS) { FakeAnswer.Value(listOf(row(2), row(1), row(3, active = false))) }
        val p = ShelfPresenter(f.categories, f.context, CategoryShelf.Roots)
        assertTrue(p.state.value.loading)
        runCurrent()
        assertEquals(listOf(2, 1), p.state.value.categories.map { it.id })
        assertEquals(false, p.state.value.loading)
        assertEquals(0, f.count(Ops.FEATURED))
    }

    @Test
    fun aFailedShelfIsReadAgainOnRetry() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.FEATURED) { refusal("error.500.internal", 500) }
        val p = ShelfPresenter(f.categories, f.context, CategoryShelf.Featured)
        runCurrent()
        assertEquals(false, p.state.value.loading)
        assertTrue(p.state.value.error != null)
        f.transport.on(Ops.FEATURED) { FakeAnswer.Value(listOf(row(1))) }
        p.dispatch(ShelfIntent.Refresh)
        runCurrent()
        assertNull(p.state.value.error)
        assertEquals(1, p.state.value.categories.size)
    }

    @Test
    fun aRootOpensTilesAndALoneWrapperIsSkipped() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { FakeAnswer.Value(row(1, slug = "home", children = listOf(10))) }
        val answers = ArrayDeque(
            listOf(listOf(row(10, parent = 1, children = listOf(100, 101))), listOf(row(100, parent = 10, ancestors = "1,10"), row(101, parent = 10, ancestors = "1,10"))),
        )
        f.transport.on(Ops.CHILDREN) { FakeAnswer.Value(answers.removeFirst()) }
        val p = CategoryPresenter(f.categories, f.context, "home")
        runCurrent()
        assertEquals(BrowseStage.Tiles, p.state.value.stage)
        assertEquals(listOf(100, 101), p.state.value.entries.filterIsInstance<CategoryEntry.Row>().map { it.category.id })
        assertEquals(listOf(1), p.state.value.path.map { it.id })
    }

    @Test
    fun aSubcategoryIsAFeedWithItsPathAndAValueNarrowsIt() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { FakeAnswer.Value(row(10, parent = 1, expandBy = "condition")) }
        f.transport.on(Ops.BY_ID) { FakeAnswer.Value(row(1, children = listOf(10))) }
        f.transport.on(Ops.CHILDREN) { FakeAnswer.Value(listOf(value("new"), value("used"))) }
        val p = CategoryPresenter(f.categories, f.context, "c10")
        runCurrent()
        assertEquals(BrowseStage.Feed, p.state.value.stage)
        assertEquals(listOf(1, 10), p.state.value.path.map { it.id })
        val used = p.state.value.entries[1] as CategoryEntry.Value
        p.dispatch(CategoryIntent.Select(used))
        runCurrent()
        assertEquals(used, p.state.value.selected)
        p.dispatch(CategoryIntent.Select(used))
        runCurrent()
        assertNull(p.state.value.selected, "picking the picked value shows everything again")
    }

    @Test
    fun theCategoryIsShownBeforeItsAncestorsAreRead() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { FakeAnswer.Value(row(10, parent = 1)) }
        f.transport.on(Ops.BY_ID) { refusal("error.404.not_found", 404) }
        val p = CategoryPresenter(f.categories, f.context, "c10")
        runCurrent()
        assertEquals(listOf(10), p.state.value.trail.map { it.id }, "an ancestor that cannot be read is left out")
        assertNull(p.state.value.error)
        assertEquals(0, f.count(Ops.CHILDREN), "a category without children asks for none")
    }

    @Test
    fun aSkippedLevelOpenedByItsAddressLooksLikeItsParent() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { FakeAnswer.Value(row(10, parent = 1, children = listOf(100), childrenAs = ChildrenAs.Transparent)) }
        f.transport.on(Ops.BY_ID) { FakeAnswer.Value(row(1, children = listOf(10, 11))) }
        f.transport.on(Ops.CHILDREN) { FakeAnswer.Value(listOf(row(100, parent = 10, ancestors = "1,10"))) }
        val p = CategoryPresenter(f.categories, f.context, "c10")
        runCurrent()
        assertEquals(BrowseStage.Tiles, p.state.value.stage)
        assertEquals(1, p.state.value.entries.size)
    }

    @Test
    fun aPickedValueTheServerNoLongerOffersIsDropped() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { FakeAnswer.Value(row(10, expandBy = "condition")) }
        var values = listOf(value("new"), value("used"))
        f.transport.on(Ops.CHILDREN) { FakeAnswer.Value(values) }
        val p = CategoryPresenter(f.categories, f.context, "c10")
        runCurrent()
        p.dispatch(CategoryIntent.Select(p.state.value.entries[1] as CategoryEntry.Value))
        runCurrent()
        assertEquals("used", p.state.value.selected?.value)
        values = listOf(value("new"))
        p.dispatch(CategoryIntent.Refresh)
        runCurrent()
        assertEquals(1, p.state.value.entries.size)
        assertNull(p.state.value.selected)
    }

    @Test
    fun anUnknownAddressIsNotFound() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { refusal("error.404.categories_slug_not_found", 404) }
        val p = CategoryPresenter(f.categories, f.context, "nowhere")
        runCurrent()
        assertTrue(p.state.value.notFound)
        assertEquals(CategoriesErrorReason.NotFound, p.state.value.error?.reason)
        assertNull(p.state.value.stage)
    }

    @Test
    fun entriesThatArriveLaterClearTheirErrorAndKeepTheCategory() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { FakeAnswer.Value(row(1, slug = "home", children = listOf(10))) }
        f.transport.on(Ops.CHILDREN) { refusal("error.503.unavailable", 503) }
        val p = CategoryPresenter(f.categories, f.context, "home")
        runCurrent()
        assertTrue(p.state.value.error != null)
        assertTrue(p.state.value.entries.isEmpty())
        f.transport.on(Ops.CHILDREN) { FakeAnswer.Value(listOf(row(10, parent = 1))) }
        f.cache.invalidate(KeyPattern.exact(CategoriesKeys.listCategoriesChildren(1)))
        runCurrent()
        assertEquals(1, p.state.value.entries.size)
        assertNull(p.state.value.error)
        assertEquals(1, p.state.value.category?.id)
    }

    @Test
    fun aHiddenCategoryIsAnUnknownAddress() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { FakeAnswer.Value(row(10, active = false)) }
        val p = CategoryPresenter(f.categories, f.context, "c10")
        runCurrent()
        assertTrue(p.state.value.notFound)
        assertNull(p.state.value.category)
    }

    @Test
    fun aHeldCategoryTheServerNoLongerKnowsIsDropped() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { FakeAnswer.Value(row(10)) }
        val p = CategoryPresenter(f.categories, f.context, "c10")
        runCurrent()
        assertEquals(10, p.state.value.category?.id)
        f.transport.on(Ops.BY_SLUG) { refusal("error.404.categories_slug_not_found", 404) }
        p.dispatch(CategoryIntent.Refresh)
        runCurrent()
        assertTrue(p.state.value.notFound)
        assertNull(p.state.value.category)
        f.transport.on(Ops.BY_SLUG) { refusal("error.500.internal", 500) }
        val next = CategoryPresenter(f.categories, f.context, "c10")
        runCurrent()
        assertNull(next.state.value.category, "the dropped row is not served again")
    }

    @Test
    fun aHeldCategoryStaysWhenARevalidationFails() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { FakeAnswer.Value(row(10)) }
        val p = CategoryPresenter(f.categories, f.context, "c10")
        runCurrent()
        f.transport.on(Ops.BY_SLUG) { refusal("error.500.internal", 500) }
        p.dispatch(CategoryIntent.Refresh)
        runCurrent()
        assertEquals(10, p.state.value.category?.id)
        assertNull(p.state.value.error)
    }

    @Test
    fun theLevelAPersonStoppedAtStaysOnThePathWhenAPointerStandsBesideIt() = runTest {
        val f = Fixture(this)
        f.transport.on(Ops.BY_SLUG) { FakeAnswer.Value(row(100, parent = 10, ancestors = "1,10")) }
        val ancestors = ArrayDeque(listOf(row(1, children = listOf(10)), row(10, parent = 1, children = listOf(100))))
        f.transport.on(Ops.BY_ID) { FakeAnswer.Value(ancestors.removeFirst()) }
        f.transport.on(Ops.CHILDREN) { FakeAnswer.Value(listOf(row(10, parent = 1, children = listOf(100)), link(50))) }
        val p = CategoryPresenter(f.categories, f.context, "c100")
        runCurrent()
        assertEquals(listOf(1, 10, 100), p.state.value.trail.map { it.id })
    }
}
