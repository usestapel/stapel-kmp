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
- categories: `CategoryRepository.fields(categoryId)` — the fields a listing of a category is asked, as the JSON
  documents the server describes them with, held like the catalogue.
- categories-ui: `CategoryPicker` — picks one category level by level, for a form that files something under it.
