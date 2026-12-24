# stapel-categories

Category catalogue domain library: the generated client of the `stapel-categories` backend
(`CategoriesApi`, models, typed errors, cache keys), the browse rules (what is a grid of tiles and what is
a feed), the catalogue repository and headless presenters. No Compose, no platform SDK. The catalogue
reads are public; the client's staff and service operations need a session.

Coordinates: `io.github.usestapel:stapel-categories` (provisional group).

```kotlin
// Koin: runtimeModule(platform), networkModule(env), categoriesModule() + a ManagedStapelCache binding.
val categories: StapelCategories = koin.get()

categories.catalog.shelf(CategoryShelf.Roots).collect { /* Resource<List<Category>> */ }
categories.catalog.bySlug("garden").collect { /* Resource<Category> */ }

val page = CategoryPresenter(categories, PresenterContext(scope), slug = "garden")
page.state.value.stage     // Tiles | Feed
page.state.value.entries   // subcategories, pointers and values, skipped levels already replaced
```
