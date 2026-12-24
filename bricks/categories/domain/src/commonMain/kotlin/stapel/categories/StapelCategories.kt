package stapel.categories

import stapel.cache.StapelCache
import stapel.categories.api.CategoriesApi
import stapel.categories.repo.CategoryRepository

/**
 * The categories library's façade: everything a project wires, built from plain values
 * (`di.categoriesModule()` is one way to call it).
 *
 * @param api the generated client. The catalogue reads made here are public; its staff and service
 *   operations need a session.
 * @param cache the app's cache.
 */
public class StapelCategories(
    /** The generated client. */
    public val api: CategoriesApi,
    cache: StapelCache,
) {
    /** The catalogue, level by level. */
    public val catalog: CategoryRepository = CategoryRepository(api, cache)
}
