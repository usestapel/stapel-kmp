package stapel.categories.repo

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.serialization.builtins.ListSerializer
import stapel.cache.QuerySpec
import stapel.cache.StapelCache
import stapel.categories.api.CategoriesApi
import stapel.categories.api.CategoriesKeys
import stapel.categories.api.CategoriesOperations
import stapel.categories.api.model.CategoryChild
import stapel.categories.catalog.browseEntries
import stapel.categories.catalog.skippedLevels
import stapel.categories.internal.planned
import stapel.categories.internal.toDomain
import stapel.categories.internal.toEntries
import stapel.categories.internal.visible
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.CategoryShelf
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.result.state.map
import stapel.categories.api.model.Category as CategoryDto

/**
 * The category catalogue, read level by level: public and app-scoped, so it is shown without a session
 * and survives a sign-out. Held levels are shown at once and revalidated.
 *
 * @param api the generated client.
 * @param cache the app's cache.
 */
public class CategoryRepository(private val api: CategoriesApi, private val cache: StapelCache) {
    private val rows = ListSerializer(CategoryDto.serializer())
    private val rootsSpec: QuerySpec<List<CategoryDto>> =
        planned(CategoriesOperations.listCategoriesRoots.id, CategoriesKeys.listCategoriesRoots(), rows)
    private val featuredSpec: QuerySpec<List<CategoryDto>> =
        planned(CategoriesOperations.listCategoriesCarousel.id, CategoriesKeys.listCategoriesCarousel(), rows)

    private fun childrenSpec(id: Int): QuerySpec<List<CategoryChild>> =
        planned(CategoriesOperations.listCategoriesChildren.id, CategoriesKeys.listCategoriesChildren(id), ListSerializer(CategoryChild.serializer()))

    private fun idSpec(id: Int): QuerySpec<CategoryDto> =
        planned(CategoriesOperations.getCategories.id, CategoriesKeys.getCategories(id), CategoryDto.serializer())

    private fun slugSpec(slug: String): QuerySpec<CategoryDto> =
        planned(CategoriesOperations.getCategoriesBySlug.id, CategoriesKeys.getCategoriesBySlug(slug), CategoryDto.serializer())

    /** The categories of [shelf] as a load state, in the operator's order. */
    public fun shelf(shelf: CategoryShelf): Flow<Resource<List<Category>>> = when (shelf) {
        CategoryShelf.Roots -> cache.observe(rootsSpec) { api.listCategoriesRoots() }
        CategoryShelf.Featured -> cache.observe(featuredSpec) { api.listCategoriesCarousel() }
    }.map { r -> r.map { it.visible() } }

    /** The category at the address [slug]. An unknown address fails with a `NotFound` reason. */
    public fun bySlug(slug: String): Flow<Resource<Category>> =
        cache.observe(slugSpec(slug)) { api.getCategoriesBySlug(slug) }.map { r -> r.map { it.toDomain() } }

    /**
     * The entries browsing shows under the category [id]: its children with the skipped levels replaced
     * by their own children ([browseEntries]). A skipped level that cannot be read keeps its own tile.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    public fun entries(id: Int): Flow<Resource<List<CategoryEntry>>> =
        cache.observe(childrenSpec(id)) { api.listCategoriesChildren(id) }.mapLatest { r ->
            r.map { children ->
                val entries = children.toEntries()
                val inside = HashMap<Int, List<CategoryEntry>>()
                for (level in skippedLevels(entries)) {
                    val read = cache.get(childrenSpec(level.id)) { api.listCategoriesChildren(level.id) }
                    if (read is StapelResult.Ok) inside[level.id] = read.value.toEntries()
                }
                browseEntries(entries) { inside[it.id] }
            }
        }

    /**
     * The path from the root to [category], inclusive. An ancestor that cannot be read is left out, so a
     * path never names a category a reader cannot open.
     */
    public suspend fun path(category: Category): List<Category> {
        val ancestors = category.ancestorIds.mapNotNull { id ->
            when (val r = cache.get(idSpec(id)) { api.getCategories(id) }) {
                is StapelResult.Ok -> r.value.toDomain().takeUnless { it.hidden }
                is StapelResult.Err -> null
            }
        }
        return ancestors + category
    }

    /** Marks the whole catalogue stale: every observed level is read again. */
    public suspend fun refresh() {
        cache.invalidate(CategoriesKeys.all)
    }
}
