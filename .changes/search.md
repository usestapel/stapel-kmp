---
level: minor
modules: [stapel-search, stapel-search-ui]
---
The search brick: a search with its results, filters and suggestions.

- search (new): the client generated from stapel-search 0.18.6; `SearchQuery`, one immutable search that is
  also its address (the web's parameter names); the filter rules (`panel`, `active`, `toggle`, `narrow`,
  `remove`); `StapelSearch.results` (`page`, `count`, `suggest`), `SearchPresenter`, `FilterDraftPresenter`,
  `searchModule()`. Searching is public.
- search-ui (new): `SearchBrick(open, card, images, screens)` with `/s`, equal to the web pair's manifest
  entry; the card of a result is the host's (`SearchCardSlot`, a plain `SearchCard` by default); filters are
  edited as a draft with a live count; `SearchFeed` for a host's own page. The ranking disclosure page is not
  here yet.
- search, search-ui: the default card reads the fields a backend really stores (`location_label`), money is
  grouped and carries its currency's sign on the card, in the hint of a range and on its chip
  (`RangeAxis.currency`, `ActiveFilter.Between.currency`); `SearchHit` gives a host's card `publishedAt`,
  `description`, `badges` and `titleFeatures` (`SearchBadge`).
- search, search-ui: the category of a search is one of its removable chips (`ActiveFilter.Category`,
  `SearchAnswer.category`, `SearchState.category`), so a link into a category can be seen and widened. An
  exhaustive `when` over `ActiveFilter` needs the new branch.
- search-ui: `SearchFeed(…, onQueryChange)` hands every change of its filters and order to the page around it and
  shows the search it is given back, so a host can keep it in its own address and restore it after a reload.
- search-ui: what `SearchBrick` is given holds for the whole app: `SearchFeed(query, onOpen)` on any page uses the
  brick's card, pictures, screens and service. `SearchBrick(categoryNames)` (`SearchCategoryNames`) names a
  category on its chip.
- search, search-ui: `SearchBox`, a search field with suggestions for a host's own page; it opens the search page and
  never moves what is under it (`SearchBoxPresenter`).
- search-ui: a row of chips fades out at an edge with more behind it.
- search-ui: `SearchBrick(measure)` (`LocalSearchMeasure`, `SearchScreen(measure)`): how wide the search page may grow;
  `PaneMeasure.Wide` as before, `PaneMeasure.Full` for the whole window.
- search-ui: `LocalSearchMeasure` is nullable and means what the measure locals of the catalogue and listings bricks mean:
  the subtree's word when not null, else what `SearchBrick(measure)` was given, else `PaneMeasure.Wide`. Before, the
  brick's word stood over a subtree's on the brick's page. A host that read `LocalSearchMeasure.current` adds its own
  default: `LocalSearchMeasure.current ?: PaneMeasure.Wide`.
