# stapel-categories-ui — seams and invariants

- **Material-free:** only `stapel-ui` wrappers and slots; Material reaches tests only.
- **Stateless screens:** `CatalogScreen`, `CategoryScreen` take the domain presenter's state and emit its
  intents; navigation leaves through callbacks. `CategoriesScreens` is the override table.
- **What the host overrides:** `CategoriesBrick(feed, images, screens)`; nothing else is a seam.
- **`CategoryFeedSlot`:** the items of a category are the host's. This library depends on no search or
  item library; the slot receives the category and the picked value (`CategoryFeed`), whose
  `category.path` is the form a search takes a category in.
- **`CategoryImages`:** an icon reference is opaque. The default draws addresses and drops the rest; an app
  passes a resolver that knows its media layout.
- **`CategoryPicker`:** picks one category level by level, for a host's form (a listing being written). It
  reads the catalogue itself, keeps its place in memory only, and hands out the id as text with the path
  as a label. The values a category is browsed by are not offered: they are a filter, not a category.
- **Tiles:** a plain skin surface, no gradient or pattern behind the picture; at most two levels.
- **Events and test tags:** `CategoriesUiEvents` and `CategoriesTestTags`, both set where the handler is.
- **Strings:** `CategoriesUiBundle` (en, ru), the web pair's key names. A category name the server marks as
  a translation key is looked up in the app's strings; so are a value's label and the axis name.
- **Navigation:** `categoriesNavContribution`, equal to the web manifest (`WebParityTest`).
- **Descriptor:** `stapel.categories.ui.di.CategoriesBrick(feed, images, screens)`; its pages are public.
- **Do not:** add Material or Coil; write literal user-facing text; navigate from a screen.
- **Not here (v0):** Russian error texts (the backend's `errors.ru.json` is not generated in yet), the
  search within categories, pull to refresh, a redirect from a skipped level's address.
