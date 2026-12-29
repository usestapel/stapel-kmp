package stapel.categories.repo

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transform
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import stapel.cache.QuerySpec
import stapel.cache.StapelCache
import stapel.categories.api.CategoriesApi
import stapel.categories.api.CategoriesKeys
import stapel.categories.api.CategoriesOperations
import stapel.categories.api.error.CategoriesApiError
import stapel.categories.api.model.CategoryChild
import stapel.categories.api.model.FeatureEffective
import stapel.categories.catalog.browseEntries
import stapel.categories.catalog.skippedLevels
import stapel.categories.error.CategoriesError
import stapel.categories.error.CategoriesErrorReason
import stapel.categories.internal.planned
import stapel.categories.internal.toDomain
import stapel.categories.internal.toEntries
import stapel.categories.internal.visible
import stapel.categories.model.Category
import stapel.categories.model.CategoryEntry
import stapel.categories.model.CategoryShelf
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.result.state.map
import stapel.wire.KeyPattern
import stapel.wire.WireJson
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

    /**
     * The category at the address [slug]. An unknown address fails with a `NotFound` reason, and so does a
     * hidden category. A held category the server no longer knows is dropped from the cache; any other
     * failed revalidation keeps it.
     */
    public fun bySlug(slug: String): Flow<Resource<Category>> {
        val spec = slugSpec(slug)
        return cache.observe(spec) { api.getCategoriesBySlug(slug) }.transform { r ->
            val gone = (r as? Resource.Ready)?.freshness?.refreshError
                ?.takeIf { CategoriesError.of(it).reason == CategoriesErrorReason.NotFound }
            if (gone != null) {
                cache.remove(KeyPattern.exact(spec.key))
                emit(Resource.Failed(gone))
                return@transform
            }
            val read = r.map { it.toDomain() }
            emit(if (read is Resource.Ready && read.data.hidden) Resource.Failed(unknownAddress(slug)) else read)
        }
    }

    private fun unknownAddress(slug: String) = CategoriesApiError.CategoriesSlugNotFound(
        ErrorEnvelope(ErrorCode("error.404.categories_slug_not_found"), 404, ErrorParams(mapOf("slug" to slug))),
    )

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

    /**
     * How many entries the parents on [path] show, for [stapel.categories.catalog.browsePath]. Read only
     * where the server's child count, which leaves pointers out, could make a level look skipped. A parent
     * that cannot be read is absent.
     */
    public suspend fun entryCounts(path: List<Category>): Map<Int, Int> {
        val counts = HashMap<Int, Int>()
        for ((parent, child) in path.zipWithNext().dropLast(1)) {
            if (parent.childCount != 1 || !child.hasSubcategories) continue
            val read = cache.get(childrenSpec(parent.id)) { api.listCategoriesChildren(parent.id) }
            if (read is StapelResult.Ok) counts[parent.id] = read.value.toEntries().size
        }
        return counts
    }

    /**
     * The fields a listing of the category [categoryId] is asked, inherited ones included, in the form's order:
     * each as the JSON document the server describes it with, for the form engine of whichever library draws
     * the form. Held like the catalogue, so a form opens without the network once it was read.
     *
     * @param categoryId the category as a listing names it: its id as text.
     */
    public suspend fun fields(categoryId: String): StapelResult<List<JsonObject>, CategoriesError> {
        val id = categoryId.toIntOrNull() ?: return StapelResult.Err(CategoriesError.of(unknownAddress(categoryId)))
        val spec = planned(CategoriesOperations.listCategoriesFeatures.id, CategoriesKeys.listCategoriesFeatures(id), ListSerializer(FeatureEffective.serializer()))
        return when (val read = cache.get(spec) { api.listCategoriesFeatures(id) }) {
            is StapelResult.Ok -> StapelResult.Ok(read.value.map { WireJson.encodeToJsonElement(FeatureEffective.serializer(), it).jsonObject })
            is StapelResult.Err -> StapelResult.Err(CategoriesError.of(read.error))
        }
    }

    /** Marks the whole catalogue stale: every observed level is read again. */
    public suspend fun refresh() {
        cache.invalidate(CategoriesKeys.all)
    }
}
