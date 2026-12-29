---
level: minor
modules: [stapel-listings, stapel-listings-ui]
---
Listings: new library pair for the buyer's side of a board. A listing's page by its public address with a photo gallery (one photo per flick, full size with zoom, arrow keys and wheel), price, parameters and text, and slots for the seller, the ways to reach them and similar listings; a card for any list; favourites as one shared state with a screen of their own. A heart is sent as the account that pressed it or not at all: signed in again, the same account has it sent; when another account follows, `FavouriteOutcome.Failed` says so (`Favourites.ACCOUNT_CHANGED`); and a sign-in asked for by a page that was left meanwhile does not open over the next one. `ListingsBrick(favouritesMeasure)` (`LocalFavouritesMeasure`, `FavouritesScreen(measure)`) lets the favourites grow wider than `PaneMeasure.Wide`.

Since the first read of this branch (on top of main `1a2e5319`):

- `ListingsBrick(listingMeasure)` (`LocalListingMeasure`, `ListingScreen(measure)`): a listing's page grew to
  `PaneMeasure.Wide` whatever the app's pages did; now it grows as far as it is told, `PaneMeasure.Wide` by default.
  `LocalFavouritesMeasure` and `LocalListingMeasure` mean what `LocalSearchMeasure` and `LocalCategoriesMeasure` mean: the
  subtree's word when not null, else the brick's, else the default.
- `Favourites.SESSION_UNDETERMINED`: a heart pressed before the app knew who is signed in, and dropped once it knew, said
  "the account changed" (`ACCOUNT_CHANGED`). It now fails with a code and a text (en, ru) of its own.
- A press overtaken by a later one on the same listing is no longer sent again after a new sign-in when the later one
  ended with the same refusal: the outcome is `Settled` with what the server holds.
