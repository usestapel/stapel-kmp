# stapel-listings-seller-ui

The seller's side of a board of listings for Stapel clients (Compose Multiplatform, Material-free): the form a listing is
written in (`/new`) and the seller's own listings. Installed next to the listings brick.

Coordinates: `io.github.usestapel:stapel-listings-seller-ui` (depends on `stapel-listings-seller` and `stapel-listings-ui`).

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

Stories of every state: `bricks/listings/parts/seller/demo` (in the showcase gallery).
