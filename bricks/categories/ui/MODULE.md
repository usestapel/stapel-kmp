# stapel-categories-ui — seams and invariants

- **Material-free:** only `stapel-ui` wrappers and slots; Material reaches tests only.
- **Stateless screens:** `CatalogScreen`, `CategoryScreen` take the domain presenter's state and emit its
  intents; navigation leaves through callbacks. `CategoriesScreens` is the override table.
- **What the host overrides:** `CategoriesBrick(feed, images, screens, measure)`; nothing else is a seam.
- **`CategoryFeedSlot`:** the items of a category are the host's. This library depends on no search or
  item library; the slot receives the category, the picked value and what the page does for a feed
  (`CategoryFeed`): `category.path` is the form a search takes a category in, `params` / `onParams` keep the
  feed's own parameters in the page's address (`/c/:slug?…`), `open` opens an item, `unselect` takes the picked
  value off. With a search library's feed that holds no search of its own:

  ```kotlin
  CategoriesBrick(feed = { feed ->
      val picked = feed.selected?.filter.orEmpty()
      val chosen = SearchQuery.fromParams(feed.params).withCategory(feed.category.path)
      SearchFeed(
          query = picked.entries.fold(chosen) { query, (slug, value) -> query.withValues(slug, listOf(value)) },
          onOpen = { feed.open(ItemRoute(it.id)) },
          onQueryChange = { changed ->
              // A picked value taken off (or joined by another) in the feed is no longer the page's.
              val kept = picked.all { (slug, value) -> changed.filters[slug] == listOf(value) }
              val own = if (kept) picked.keys.fold(changed) { query, slug -> query.withValues(slug, emptyList()) } else changed
              feed.onParams(own.withCategory(null).toParams())
              if (!kept) feed.unselect()
          },
      )
  })
  ```
- **`CategoryImages`:** an icon reference is opaque. The default draws addresses and drops the rest; an app
  passes a resolver that knows its media layout.
- **Width** (`LocalCategoriesMeasure`; one meaning in the catalogue, search and listings bricks): how wide the default
  pages may grow, a `PaneMeasure`. The subtree's local decides when it is not null; null, the default, leaves it to what
  the brick was given (`measure`), and without the brick to `PaneMeasure.Reading`. It bounds the page, the host's feed
  with it. `PaneMeasure.Full` fills the window.
- **Tiles:** a plain skin surface, no gradient or pattern behind the picture; at most two levels.
- **Events and test tags:** `CategoriesUiEvents` and `CategoriesTestTags`, both set where the handler is.
- **Strings:** `CategoriesUiBundle` (en, ru), the web pair's key names. A category name the server marks as
  a translation key is looked up in the app's strings; so are a value's label and the axis name.
- **Navigation:** `categoriesNavContribution`, equal to the web manifest (`WebParityTest`).
- **Descriptor:** `stapel.categories.ui.di.CategoriesBrick(feed, images, screens, measure)`; its pages are public.
- **Do not:** add Material or Coil; write literal user-facing text; navigate from a screen.
- **Not here (v0):** Russian error texts (the backend's `errors.ru.json` is not generated in yet), the
  picker, search within categories, pull to refresh, a redirect from a skipped level's address.
