---
level: patch
modules: [stapel-listings-ui, stapel-categories-ui, stapel-search-ui]
---
Listings: `ListingShowcase`, a second layout of a listing's page that a host takes with its screen table: the title and the price with the heart and sharing under the photos, one line with the place, a short date and the views, the description before the parameters, long parameters folded, and from 700 dp two columns whose facts stay in sight while the page scrolls. It says when a listing is the reader's own and offers no heart and no way to write there. `ListingCardView(even = true)` and `ListingCardPlaceholder` keep a row of cards equally tall. `/l/<id>-<words>` opens the listing. Categories: `CategoryStrip`, categories in a few short rows that scroll sideways, with nothing drawn behind the pictures, and `CategoryStripPlaceholder`. Search: `SearchBox(compact = true)`, one line without a label for a bar beside other controls. Nothing changes for an app that uses none of these.
