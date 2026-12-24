# stapel-search

Search domain library: the generated client of the `stapel-search` backend (`SearchApi`, models, typed
errors), one immutable search state that is also its address, the filter rules, and headless presenters. No
Compose, no platform SDK. Searching and suggesting are public; the client's health and reindex operations need
a session.

Coordinates: `io.github.usestapel:stapel-search` (provisional group).

```kotlin
// Koin: runtimeModule(platform), networkModule(env), searchModule().
val search: StapelSearch = koin.get()

val query = SearchQuery(text = "lamp").withRange("price", SearchRange("20", "300"))
query.toQueryString()                       // q=lamp&r.price=20..300
SearchQuery.parse("q=lamp&r.price=20..300") // the same search

val page = SearchPresenter(search, PresenterContext(scope), query)
page.dispatch(SearchIntent.LoadMore)
page.state.value.results   // PagingState<SearchHit>
page.state.value.facets    // what it can be narrowed by
```
