# stapel-search-ui — seams and invariants

- **Material-free:** only `stapel-ui` wrappers and slots; Material reaches tests only.
- **Stateless screens:** `SearchScreen`, `SearchResults`, `FilterPanel` take the domain presenters' states and
  emit their intents; navigation leaves through callbacks. `SearchScreens` is the override table.
- **What the host overrides:** `SearchBrick(open, card, images, screens, categoryNames, measure)`; nothing else is a seam. What
  it is given holds for the whole app: `SearchFeed(query, onOpen)` on any page draws the brick's card, pictures and
  screens over the app's service (`BrickSeams`, carried by the brick's presenter factory). The overload that takes a
  `StapelSearch` is for wiring by hand and reads `LocalSearchImages`, `LocalSearchScreens`, `LocalSearchCategoryNames`,
  `LocalSearchMeasure`.
- **`SearchCardSlot`:** the card of a result is the host's; it gets the stored fields as the server sent them.
  The default `SearchCard` draws the usual fields of a listing and marks a paid placement; so must the host's.
  `SearchHit` names what a card needs (`title`, `price`, `currency`, `location`, `publishedAt`, `description`,
  `badges`, `titleFeatures`, `images`, `promoted`, `distanceKm`, `ownerId`); the rest is under `field(name)`.
- **Numbers:** money is grouped and carries its currency's sign (the code when there is none here); the currency of
  the price range is the one the rows share. Any other number is grouped from five digits: four may be a year.
- **`SearchImages`:** a picture reference is opaque. The default draws addresses and drops the rest.
- **Width** (`LocalSearchMeasure`): how wide the default
  page may grow, a `PaneMeasure`. The subtree's local decides when it is not null; null, the default, leaves it to what
  the brick was given (`measure`), and without the brick to `PaneMeasure.Wide`. It bounds the page; a `SearchFeed` is as
  wide as the host's page. `PaneMeasure.Full` fills the window.
- **Category scope:** a plain parameter. This library depends on no catalogue library: a category page draws
  `SearchFeed(SearchQuery(category = path), onOpen)`.
- **The category on screen:** the search page shows its category as a chip that comes off (`ActiveFilter.Category`):
  the name `SearchCategoryNames` knows, else the last slug of the server's answer, else the raw value. In a feed the category is the page's own.
- **The address:** `SearchRoute` is the whole search. The page follows its address and writes a search composed
  on screen into the address of the same entry; its own writes coming back are not searched for again (`Echoes`).
  It writes only while it is on top, and in two panes it keeps its entry (`AddressTest`).
- **A feed with an address:** with `onQueryChange` a `SearchFeed` holds no search of its own: it hands every change
  over and shows the search it is given back. The host keeps what was chosen in its own address and restores it:
  `SearchQuery.parse(address).withCategory(path)` in, `it.withCategory(null).toQueryString()` out (`FeedTest`).
- **The field** keeps the person's text; the state's replaces it only when it was set elsewhere.
- **`SearchBox(compact = true)`** is one line of 44 dp without a label (`CompactField`): a skin draws the label of its own field above it.
- **`SearchBox`:** the field for a host's own page (a home screen): suggestions while typing, `onSearch` or the
  brick's page on a submit or a picked suggestion. It reads no results (`SearchBoxPresenter`). Its height never
  changes (the button is always there, not only with text) and the suggestions are a popup over the page, so
  nothing under it moves (`SearchBoxTest`).
- **`PagedGrid`** (internal) is the one place that knows how the results are laid out; a lazy paged grid of the
  substrate would replace `PagedGrid.Foundation`.
- **Filters:** a sheet on a phone, a dialog elsewhere, over a draft. The button names a number only while it
  belongs to the draft on screen. The draft starts from the search with the text in the field, searched for or
  not; without an answer to that very search it reads its own filters, so the sheet works after a failed one.
- **Range fields** keep what the person typed, unreadable or not; only a draft opened or cleared sets them
  (`FilterDraftState.edition`).
- **Events and test tags:** `SearchUiEvents` and `SearchTestTags`, both set where the handler is. What a person
  typed is never recorded.
- **Strings:** `SearchUiBundle` (en, ru), the web pair's key names. A caption the server marks as a translation
  key is looked up in the app's strings.
- **Navigation:** `searchNavContribution`, equal to the web manifest except `search.ranking` (`WebParityTest`).
- **Descriptor:** `stapel.search.ui.di.SearchBrick(open, card, images, screens, categoryNames, measure)`; its page is public.
- **Do not:** add Material or Coil; write literal user-facing text; navigate from a screen; pick a filter for
  the person.
- **Not here (v0):** the ranking disclosure page, Russian error texts (the backend's `errors.ru.json` is not
  generated in yet), choosing a place on a map, a filter rail beside the results in a wide window.
