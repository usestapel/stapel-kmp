# stapel-categories — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.categories.api`,
  `stapel.categories.api.model`, `stapel.categories.api.error`. Inputs: `contracts/categories/` (pin to
  stapel-categories 0.26.1, contract profile 2, cache plan, ratchet; no overlay). Regenerate with
  `./gradlew :stapel-categories:stapelGenerate`; `stapelGenerateCheck` fails on any drift.
- **Seams:** the wire only through `CategoriesApi`. Ports the headless half of `@stapel/categories-react`.

## Hand-written (`src/commonMain/kotlin`)

| Package | What |
|---|---|
| `stapel.categories` | `StapelCategories` façade (`catalog`) |
| `stapel.categories.model` | `Category`, `CategoryEntry` (`Row` / `Link` / `Value`), `CategoryShelf`, `ChildrenPresentation`; DTOs never reach screens |
| `stapel.categories.catalog` | pure browse rules: `browseStage`, `childControl`, `skippedLevels`, `browseEntries`, `browsePath` |
| `stapel.categories.error` | `CategoriesError` with the typed `CategoriesErrorReason` |
| `stapel.categories.repo` | `CategoryRepository` (`shelf`, `bySlug`, `entries`, `path`, `refresh`) |
| `stapel.categories.presentation` | `ShelfPresenter` (top level or featured), `CategoryPresenter` (one category by slug) |
| `stapel.categories.di` | `categoriesModule()` (the only Koin import) |
| `stapel.categories.internal` | DTO ↔ domain mapping, read specs from the cache plan |

## Invariants (each has a test)

- At most two levels of tiles: only a root with subcategories opens a second grid; everything else is a feed.
- An expanded category (`Category.isExpanded`) has values, not subcategories: the server counts none
  (`children_count` 0), the children are read all the same, and they are a segmented choice over its feed.
- A transparent level, or a lone subcategory wrapping the next level, is replaced by its children in its
  place; one level, never two; a level that cannot be read keeps its tile.
- A level browsing skips is left out of `CategoryState.trail`; `path` keeps every ancestor.
- A name is a translation key unless the row says `translatable: false`; a value's label is always a key.
  A key nobody translated is shown as it is.
- The category is shown before its ancestors are read (a transparent level waits for its parent, whose page
  it repeats). An ancestor that cannot be read is left out.
- A pointer is never skipped. A value has no category behind it, only a filter on the parent.
- Deleted and switched-off rows are never offered; a flag the server leaves out means visible.
- The catalogue is app-scoped: it is shown signed out and survives a sign-out.

## What the host overrides

- The transport, the cache and the clock come from the app's graph; the library binds none of them.
- Without Koin: `StapelCategories(api, cache)`, then the presenters by constructor.

## Not here (v0)

- A category whose only children are pointers: the row's `children_count` is 0 there, so nothing says the
  children should be read. It needs a backend change.
- The whole tree (`GET /tree/`), search within categories, the cascade field, the mega menu and the staff
  editor: the operations are generated, nothing hand-written yet.
- The fields of a category are read (`CategoryRepository.fields`) and handed on as the server describes them;
  this library does not interpret them. A form does (`stapel-listings-seller`, `stapel.listings.seller.attributes`).
- The tree's nested `children` are untyped maps in the contract, so a typed tree needs a contract change.
- A retired slug: the server answers 301 with no body and the transport follows no redirect, so the page shows
  a load error, not the category at its new address.
