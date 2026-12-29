# stapel-listings-ui — seams and invariants

- **Material-free:** only `stapel-ui` wrappers and slots; Material reaches tests only.
- **Stateless screens:** `ListingScreen`, `FavouritesScreen`, `ListingCardView` take the domain presenters' states
  and emit their intents; navigation leaves through callbacks. `ListingsScreens` is the override table.
- **What the host overrides:** `ListingsBrick(signIn, slots, images, screens, favouritesMeasure, listingMeasure)`; nothing else is a seam. What
  it is given holds for the whole app: a `ListingCardView` on any page (search results, a shelf) draws its photo by the
  brick's `images` and its date in the device's time zone (`BrickSeams`, carried by the brick's presenter factory).
  `LocalListingsImages`, `LocalListingsScreens`, `LocalFavouritesMeasure`, `LocalListingMeasure` and `LocalListingsTimeZone` are null
  unless a subtree wants something else. An app without the brick gets the defaults: addresses, `DefaultListingsScreens`, UTC.
- **`ListingSlots`:** the path to the category, the seller, the ways to reach the seller, similar listings, sharing
  and reporting are the host's. This library depends on no catalogue, chat, profile or search library. An absent
  slot leaves no gap.
- **The contact bar** is laid out here and filled by the host. On a narrow page it stays at the bottom above the
  system bars (`insets`) and the host's floating chrome (`LocalStapelBottomChromeInset`); from 840 dp of page width
  it stands beside the photos. A listing off the board has none.
- **`ListingShowcase`** is the same page laid out for choosing: title and price under the photos, one line of facts, the
  description before the folded parameters, two columns from 700 dp whose side stays in sight (`internal/Beside.kt`).
  A host takes it with its screen table; the brick has no switch for it. Whether the listing is the reader's own
  (`mine`) and what to ask the seller (`questions`) are the host's to say: this library does not know who reads.
- **Even cards:** `ListingCardView(even = true)` and `ListingCardPlaceholder` are equally tall at one width, so a row of
  cards does not jump when the listings arrive.
- **`ListingsImages`:** a photo reference is opaque. The default draws addresses and drops the rest.
- **Hearts:** the card, the page and the favourites draw one state (`StapelListings.favourites`). A host's own list
  takes it from `rememberListingHearts`. With nobody signed in a heart calls the host's sign-in and nothing else.
  When the reader changes, the cards on screen are asked about again (`stapel-listings`, "A row's own word").
- **Width** (`LocalFavouritesMeasure`, `LocalListingMeasure`): how wide a default page may grow, a `PaneMeasure`. The subtree's local decides when it is not null; null, the default,
  leaves it to what the brick was given (`favouritesMeasure`, `listingMeasure`), and without the brick to
  `PaneMeasure.Wide`. It bounds the page; a host's slot is as wide as its page. `PaneMeasure.Full` fills the window.
- **The gallery:** `GalleryPager` (internal) is the one place that knows how the strip moves: it follows the finger,
  settles on the nearest photo, moves one photo per flick and leaves a vertical gesture to the page. A gallery of
  the substrate would replace `GalleryPager.Foundation`. Full size it is the substrate's `StapelMediaViewer`
  (`ListingPhotosViewer`), which is started again at the next photo for a key, a button or a roll of the wheel.
  Its `start` and `onPhoto` are indices into the host's `photos`, those that cannot be drawn included.
- **Absence is not an error:** removed, no longer published and unknown are said in words, without a retry.
- **`PagedGrid`** (internal) is the one place that knows how the favourites are laid out.
- **Money and dates:** `internal/Texts.kt`, until the substrate writes them. Dates are in the device's time zone.
- **Events and test tags:** `ListingsUiEvents` and `ListingsTestTags`, both set where the handler is. No text of a
  listing is recorded.
- **Strings:** `ListingsUiBundle` (en, ru), the web pair's key names where it says the same. A text the server marks
  as a translation key is looked up in the app's strings, and falls back to what stands for it.
- **Navigation:** `listingsNavContribution`, equal to the web manifest except the seller's `listings.compose` and
  `listings.mine` (`WebParityTest`). `/l/<id>-<words>` opens the listing by its id. A listing is public; the favourites need a session.
- **Do not:** add Material or Coil; write literal user-facing text; navigate from a screen; offer a way to reach the
  seller of a listing that is off the board.
- **Not here (v0):** composing and editing a listing, the seller's own listings, the badges on a card, a public
  address by slug (the contract has none), a back button (it is the app shell's).
