# stapel-search-ui

The search screens of Stapel clients (Compose Multiplatform, Material-free): a field with suggestions,
removable filters, a filters sheet with a live count, sorting, and a result grid that reads on.

Coordinates: `io.github.usestapel:stapel-search-ui` (depends on `stapel-search`).

```kotlin
val app = stapelApp(PlatformContext()) {
    environment(environment)
    bricks(SearchBrick(open = { navigator.navigate(MyListing(it.id)) }, card = { hit, onOpen -> MyCard(hit, onOpen) }))
}
```

The results on a page of your own: `SearchFeed(search, SearchQuery(category = "3/7"), onOpen = { … })`.

Replace one screen: `object MyScreens : SearchScreens by DefaultSearchScreens { override fun Results(…) }`,
passed as `SearchBrick(screens = MyScreens)`.

Stories of every state: `bricks/search/demo` (in the showcase gallery).
