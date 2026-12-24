# stapel-search — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.search.api`,
  `stapel.search.api.model`, `stapel.search.api.error`. Inputs: `contracts/search/` (pin to stapel-search
  0.18.6, contract profile 2, ratchet; no overlay, no cache plan). Regenerate with
  `./gradlew :stapel-search:stapelGenerate`; `stapelGenerateCheck` fails on any drift.
- **Seams:** the wire only through `SearchApi`. Ports the headless half of `@stapel/search-react`.

## Hand-written (`src/commonMain/kotlin`)

| Package | What |
|---|---|
| `stapel.search` | `StapelSearch` façade (`results`) |
| `stapel.search.model` | `SearchQuery` (one immutable search, inverse with its address), `SearchRange`, `SearchArea`, `SearchAnswer`, `SearchHit`, `HitCount`, `SearchFacets`, `SearchSuggestions`; DTOs never reach screens |
| `stapel.search.facet` | pure filter rules: `panel`, `active`, `choose`, `toggle`, `narrow`, `remove` |
| `stapel.search.error` | `SearchError` with the typed `SearchErrorReason` |
| `stapel.search.repo` | `SearchRepository` (`page`, `count`, `countWithFacets`, `suggest`) |
| `stapel.search.presentation` | `SearchPresenter` (a search and its results), `FilterDraftPresenter` (filters before they are applied) |
| `stapel.search.di` | `searchModule()` (the only Koin import) |
| `stapel.search.internal` | DTO ↔ domain mapping, the address codec |

## Invariants (each has a test)

- A search survives its address; the parameter names are the web's. What cannot be read is left out, never an error.
- A change to a search drops its position. The order by distance goes with the point it needs.
- An empty value is not written to an address. A text is never cut inside a character.
- Reversed ends of a range are swapped, wherever they come from.
- The latest search wins: a slow answer to an earlier one, a late page and a late count are never shown.
- A failed refresh or next page keeps the rows; a failed NEW search does not show the rows of the old one as its own.
- A lost position (`BadCursor`) starts the search over from its top, on opening and on paging; when the next
  position is lost again right away the next page fails, and a retry starts over.
- A suggested category is entered without the filters, place, seller and order of the search on screen: its
  count was made without them.
- Nothing is picked for the person, a lone value included.
- A value no document has is offered only while picked; what a search is narrowed by always has a control that
  takes it off, known to the answer or not.
- Changing a filter drops the values of the filters depending on it, at any depth.
- A draft reaches the search only when confirmed. Its number is read once the changes pause; while it is
  unknown the draft can still be confirmed. A draft opened without filters of its own search reads them.
- A count is exact, a floor or unknown; unknown is never zero.
- A caption keeps what the server said about it: words, or a translation key.

## What the host overrides

- The transport and the clock come from the app's graph; the library binds neither.
- Without Koin: `StapelSearch(api)`, then the presenters by constructor.

## Not here (v0)

- The ranking disclosure (`GET /ranking`), health and reindex: generated, nothing hand-written.
- What the server understood from the text (`query_understanding`) and switching that off (`qu`), the bands of
  a ranked radius (only `SearchHit.nearby`), what an engine could not do (`degraded`), the dropped filters.
- Looking a value up in its dictionary: the filters offer the values the answer counted.
- A cache: an answer is a moment.
