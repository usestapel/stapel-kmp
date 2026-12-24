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
