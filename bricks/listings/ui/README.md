# stapel-listings-ui

The buyer's side of a board of listings for Stapel clients (Compose Multiplatform, Material-free): the card of a
listing, a listing's page with its photo gallery, and the favourites.

Coordinates: `io.github.usestapel:stapel-listings-ui` (depends on `stapel-listings`).

```kotlin
val app = stapelApp(PlatformContext()) {
    environment(environment)
    bricks(
        ListingsBrick(
            signIn = { navigator.navigate(MySignIn) },
            slots = { ListingSlots(seller = { MySeller(it.sellerId) }, contact = { listing -> myContactButtons(listing) }) },
            images = MyListingImages,
        ),
    )
}
```

A card in a list the app reads itself, a search for one:

```kotlin
val cards = hits.mapNotNull { ListingCard.of(it.id, it.title, it.price, it.currency, photo = it.images.firstOrNull(), place = it.location) }
val hearts = rememberListingHearts(cards, onSignInRequired = { navigator.navigate(MySignIn) })
ListingCardView(card, hearts.saved(card), { hearts.toggle(card) }, { navigator.navigate(ListingRoute.of(card.id)) })
```

Replace one screen: `object MyScreens : ListingsScreens by DefaultListingsScreens { override fun Favourites(…) }`,
passed as `ListingsBrick(screens = MyScreens)`.

An app people sell in adds the seller's side: the form a listing is written in (`/new`) and the seller's own listings.

```kotlin
bricks(
    ListingsBrick(…),
    ListingsSellerBrick(
        signIn = { navigator.navigate(MySignIn) },
        config = SellerConfig(currency = "EUR"),
        slots = { ComposeSlots(category = MyCategoryPicker, place = MyPlaceControl) },
    ),
)
```

It offers what the graph has: bind a `ListingFieldsSource` (the forms of the categories), a `MediaUploader` (photos), and
where wanted a `SellerCapabilitiesSource`, a `ListingAssistant` and a `PublishGate`.

Stories of every state: `bricks/listings/demo` (in the showcase gallery).
