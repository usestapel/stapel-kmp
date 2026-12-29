---
level: minor
modules: [stapel-categories, stapel-categories-ui]
---
The categories brick: the category catalogue.

- categories (new): the client generated from stapel-categories 0.26.1; `StapelCategories.catalog`
  (`shelf`, `bySlug`, `entries`, `path`, `refresh`), the browse rules (`browseStage`, `childControl`,
  `browseEntries`, `browsePath`), `ShelfPresenter`, `CategoryPresenter`, `categoriesModule()`. The catalogue reads are public.
- categories-ui (new): `CategoriesBrick(feed, images, screens)` with `/c` and `/c/:slug`, equal to the web
  pair's manifest; the items of a category are the host's (`CategoryFeedSlot`), icon references are resolved
  by the host (`CategoryImages`); `FeaturedCategories` and `CategoryTileGrid` for a host's own screen.
- categories-ui: `CategoryFeed` gives the host's feed what a page has: `params` and `onParams` keep the feed's
  filters in the address (`CategoryRoute.params`, `/c/:slug?…`), `open` opens an item, `unselect` takes the picked
  value off. No composition local is needed for it.
- categories-ui: a row of chips fades out at an edge with more behind it; the tiles of a row are equally tall.
- categories-ui: `CategoriesBrick(measure)` (`LocalCategoriesMeasure`, `CatalogScreen(measure)`, `CategoryScreen(measure)`):
  how wide both pages may grow; `PaneMeasure.Reading` as before, `PaneMeasure.Full` for the whole window.
- categories-ui: `LocalCategoriesMeasure` is nullable and means what the measure locals of the search and listings bricks
  mean: the subtree's word when not null, else what `CategoriesBrick(measure)` was given, else `PaneMeasure.Reading`.
  Before, the brick's word stood over a subtree's on the brick's pages. A host that read `LocalCategoriesMeasure.current`
  adds its own default: `LocalCategoriesMeasure.current ?: PaneMeasure.Reading`.
