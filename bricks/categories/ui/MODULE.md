# stapel-categories-ui — seams and invariants

- **Material-free:** only `stapel-ui` wrappers and slots; Material reaches tests only.
- **Stateless screens:** `CatalogScreen`, `CategoryScreen` take the domain presenter's state and emit its
  intents; navigation leaves through callbacks. `CategoriesScreens` is the override table.
- **What the host overrides:** `CategoriesBrick(feed, images, screens, measure, minTileWidth, belowCatalog,
  belowCategory)`; nothing else is a seam.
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
- **Width** (`LocalCategoriesMeasure`): how wide the default
  pages may grow, a `PaneMeasure`. The subtree's local decides when it is not null; null, the default, leaves it to what
  the brick was given (`measure`), and without the brick to `PaneMeasure.Reading`. It bounds the page, the host's feed
  with it. `PaneMeasure.Full` fills the window.
- **Tiles:** a plain skin surface, no gradient or pattern behind the picture; at most two levels. A tile is at least
  `minTileWidth` wide (104 dp). When a word of a caption does not fit, all captions of the grid become smaller
  together, to 88 % of their size at the least and not at all when the system's font is enlarged; when that is not
  enough the grid gives up columns. A picture never widens a tile and is 160 dp wide at the most, in the middle. On a
  host's own screen `CategoryTileGrid(minTileWidth)` sets the least width.
- **Under the tiles** (`CatalogScreen(below)`, `CategoryScreen(below)`; `belowCatalog` and `belowCategory` of the brick):
  the host's content in the page's scroll, drawn with the tiles only: not while they load, not over a feed; a failed
  refresh stands between the two. It does not scroll vertically itself. A project that replaces a screen passes its own.
- **`CategoryStrip`** is for a host's page about something else: a few short rows with nothing drawn behind the pictures.
  What does not fit the width is beside, never below; `CategoryStripPlaceholder` is as tall.
- **Events and test tags:** `CategoriesUiEvents` and `CategoriesTestTags`, both set where the handler is.
- **Strings:** `CategoriesUiBundle` (en, ru), the web pair's key names. A category name the server marks as
  a translation key is looked up in the app's strings; so are a value's label and the axis name.
- **Navigation:** `categoriesNavContribution`, equal to the web manifest (`WebParityTest`).
- **Descriptor:** `stapel.categories.ui.di.CategoriesBrick`; its pages are public.
- **Do not:** add Material or Coil; write literal user-facing text; navigate from a screen.
- **Not here (v0):** Russian error texts (the backend's `errors.ru.json` is not generated in yet), the
  picker, search within categories, pull to refresh, a redirect from a skipped level's address.
