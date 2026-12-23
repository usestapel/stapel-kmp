package stapel.categories

import kotlinx.coroutines.test.TestScope
import stapel.cache.ManagedStapelCache
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.categories.api.CategoriesApiClient
import stapel.categories.api.CategoriesOperations
import stapel.categories.api.model.CategoryLinkedChild
import stapel.categories.api.model.CategoryVirtualChild
import stapel.categories.api.model.ChildrenAs
import stapel.mvi.PresenterContext
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.wire.WireJson
import stapel.categories.api.model.Category as CategoryDto

/** Operation ids used by the tests. */
internal object Ops {
    val ROOTS: String = CategoriesOperations.listCategoriesRoots.id
    val FEATURED: String = CategoriesOperations.listCategoriesCarousel.id
    val CHILDREN: String = CategoriesOperations.listCategoriesChildren.id
    val BY_SLUG: String = CategoriesOperations.getCategoriesBySlug.id
    val BY_ID: String = CategoriesOperations.getCategories.id
}

internal fun row(
    id: Int,
    slug: String = "c$id",
    parent: Int? = null,
    ancestors: String = parent?.toString().orEmpty(),
    children: List<Int> = emptyList(),
    childrenAs: ChildrenAs? = null,
    active: Boolean? = true,
    deleted: Boolean? = false,
    expandBy: String = "",
    translatable: Boolean? = false,
): CategoryDto = CategoryDto(
    id = id, name = "Category $id", slug = slug, catalogIcon = "", carouselIcon = null, carouselEnabled = false, active = active,
    childrenAs = childrenAs, childrenAxisLabel = "", childrenAxisTag = "", childrenExpandBy = expandBy, childrenPks = children,
    childrenCount = children.size, features = emptyList(), translatable = translatable, tnParent = parent, tnPriority = 0,
    tnAncestorsPks = ancestors, tnChildrenPks = children.joinToString(","), revision = 1, deleted = deleted,
)

internal fun link(id: Int, children: List<Int> = emptyList()): CategoryLinkedChild = CategoryLinkedChild(
    id = id, name = "Category $id", slug = "c$id", catalogIcon = null, carouselIcon = null, carouselEnabled = false, active = true,
    childrenAs = null, childrenAxisLabel = "", childrenAxisTag = "", childrenExpandBy = "", childrenPks = children,
    childrenCount = children.size, features = emptyList(), translatable = false, tnParent = 99, tnPriority = 0,
    tnAncestorsPks = "99", tnChildrenPks = "", revision = 1, deleted = false, linked = true,
)

internal fun value(code: String): CategoryVirtualChild =
    CategoryVirtualChild(name = "Value $code", value = code, virtual = true, filter = mapOf("condition" to code))

internal fun refusal(code: String, status: Int): FakeAnswer =
    FakeAnswer.Refusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(emptyMap()), serverText = code))

/** The library over a scripted transport and a memory cache. */
internal class Fixture(scope: TestScope) {
    val transport = FakeApiTransport()
    val cache: ManagedStapelCache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope.backgroundScope, clock = scope.virtualTimeClock()))
    val categories = StapelCategories(CategoriesApiClient(transport), cache)
    val context = PresenterContext(scope.backgroundScope)

    fun count(operationId: String): Int = transport.calls.count { it.first == operationId }
}
