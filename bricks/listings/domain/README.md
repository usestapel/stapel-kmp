# stapel-listings

Listings domain library, the buyer's side: the generated client of the `stapel-listings` backend (`ListingsApi`,
models, typed errors, cache keys), one listing with its parameters ready to draw, the favourites as one shared
state, and headless presenters. No Compose, no platform SDK. Reading a listing is public; the favourites and the
client's operations of a seller need a session.

Coordinates: `io.github.usestapel:stapel-listings` (provisional group).

```kotlin
// Koin: runtimeModule(platform), networkModule(env), sessionModule(…), listingsModule() + a ManagedStapelCache binding.
val listings: StapelListings = koin.get()

listings.listings.listing(7).collect { /* Resource<Listing> */ }
listings.favourites.marks.value[7]            // true, false, or null when nobody asked yet
listings.favourites.toggle(7, shown = false)  // Settled, SignInRequired or Failed

val page = ListingPresenter(listings, PresenterContext(scope), address = "7")
page.dispatch(ListingIntent.ToggleFavourite)
page.state.value.absence   // why there is no listing here: Removed, Withdrawn or Unknown
```
