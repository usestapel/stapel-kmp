---
level: minor
modules: [stapel-listings, stapel-listings-ui]
---
Listings: new library pair for the buyer's side of a board. A listing's page by its public address with a photo gallery (one photo per flick, full size with zoom, arrow keys and wheel), price, parameters and text, and slots for the seller, the ways to reach them and similar listings; a card for any list; favourites as one shared state with a screen of their own. A heart is sent as the account that pressed it or not at all: signed in again, the same account has it sent; when another account follows, `FavouriteOutcome.Failed` says so (`Favourites.ACCOUNT_CHANGED`); and a sign-in asked for by a page that was left meanwhile does not open over the next one. `ListingsBrick(favouritesMeasure)` (`LocalFavouritesMeasure`, `FavouritesScreen(measure)`) lets the favourites grow wider than `PaneMeasure.Wide`.
