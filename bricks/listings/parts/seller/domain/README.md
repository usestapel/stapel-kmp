# stapel-listings-seller

The seller's side of the listings, headless: a listing being written and published, the seller's own listings with what
may be done to each, and the form of a category. No Compose, no platform SDK. Everything here needs a session.

Coordinates: `io.github.usestapel:stapel-listings-seller` (depends on `stapel-listings`).

```kotlin
// Koin: listingsModule() and what it needs, then listingsSellerModule(SellerConfig(currency = "EUR")).
val seller: SellerListings = koin.get()

val form = ComposePresenter(seller, PresenterContext(scope))
form.dispatch(ComposeIntent.SetTitle("Desk lamp"))
form.state.value.issues   // what the listing still owes
form.dispatch(ComposeIntent.Publish)
```
