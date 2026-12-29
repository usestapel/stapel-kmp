---
level: minor
modules: [stapel-categories, stapel-categories-ui]
---
Long words may now give fewer columns of category tiles by default, or slightly smaller captions.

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
- categories-ui: `CategoriesBrick(measure)` (`LocalCategoriesMeasure` for a subtree, `CatalogScreen(measure)`,
  `CategoryScreen(measure)`): how wide both pages may grow; `PaneMeasure.Reading` by default, `PaneMeasure.Full` for the
  whole window. The subtree's word stands over the brick's when not null.
- categories-ui: a word of a tile's caption is not broken: the captions of the grid become smaller together, to 88 % at the
  least and not when the system's font is enlarged, then the grid gives up columns. A picture is 160 dp wide at the most;
  `CategoryTileGrid(minTileWidth)` and `CategoriesBrick(minTileWidth)` set the least width of a tile (104 dp by default).
- categories-ui: `CatalogScreen(below)` and `CategoryScreen(below)`, `CategoriesBrick(belowCatalog, belowCategory)`: the
  app's own content under the tiles, in the page's scroll. Nothing is drawn there by default.
