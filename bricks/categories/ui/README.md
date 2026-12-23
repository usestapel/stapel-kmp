# stapel-categories-ui

The catalogue screens of Stapel clients (Compose Multiplatform, Material-free): the top level as tiles, a
category page (a second level of tiles, or the host's feed under the path and a filter), and a tile grid a
host places on its own screen.

Coordinates: `io.github.usestapel:stapel-categories-ui` (depends on `stapel-categories`).

```kotlin
val app = stapelApp(PlatformContext()) {
    environment(environment)
    bricks(CategoriesBrick(feed = { MyFeed(it) }, images = MyCategoryImages))
}
```

Replace one screen: `object MyScreens : CategoriesScreens by DefaultCategoriesScreens { override fun Catalog(…) }`,
passed as `CategoriesBrick(screens = MyScreens)`.

Stories of every state: `bricks/categories/demo` (in the showcase gallery).
