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
- **`ListingsImages`:** a photo reference is opaque. The default draws addresses and drops the rest.
- **Hearts:** the card, the page and the favourites draw one state (`StapelListings.favourites`). A host's own list
  takes it from `rememberListingHearts`. With nobody signed in a heart calls the host's sign-in and nothing else.
  When the reader changes, the cards on screen are asked about again (`stapel-listings`, "A row's own word").
- **Width** (`LocalFavouritesMeasure`, `LocalListingMeasure`; one meaning in the catalogue, search and listings bricks):
  how wide a default page may grow, a `PaneMeasure`. The subtree's local decides when it is not null; null, the default,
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
- **Navigation:** `listingsNavContribution`, equal to the web manifest except the seller's two, which the
  seller's side contributes (`WebParityTest`). A listing is public; the favourites need a session.
- **Do not:** add Material or Coil; write literal user-facing text; navigate from a screen; offer a way to reach the
  seller of a listing that is off the board.
- **Not here (v0):** the badges on a card, a public address by slug (the contract has none), a back button (it is the app shell's).
- **`ListingsLook`** is how another page of listings draws them the same way: the brick's `images`, a price, a text the
  server may name by key.

## The seller's side (`stapel.listings.ui.seller`)

Built on the public API above, which names nothing of it (`OneWayDependencyTest`).

- **What the host overrides:** `ListingsSellerBrick(signIn, config, slots, onPublished, screens)`, installed next to
  `ListingsBrick`; photos are drawn by what `ListingsBrick(images)` was given. `SellerScreens` is the override table.
- **Navigation:** `listingsSellerNavContribution`: `listings.compose` (`/new`, a listing is edited at `/new?id=<id>`) and
  `listings.mine`, equal to the web manifest (`SellerWebParityTest`). Both need a session. `nav-manifest.json` of this
  library lists the destinations of `ListingsBrick` only.
- **Strings, events, test tags:** `SellerUiBundle`, `SellerUiEvents`, `SellerTestTags`. What both sides say the same
  way ("Sign in", "No price", a status) is `ListingsStrings`.
- **The form** (`ComposeListingScreen`) is one step at a time and usable throughout: nothing of it is drawn before
  `ComposeState.offer`; a text field is the seller's own and takes the form's text only when `ComposeState.edition`
  says something else wrote it; what a step owes is said once the seller tried to leave it, what the server refused
  at once. Nothing a seller writes is recorded.
- **Seams left to the app** (`ComposeSlots`): the category picker (`CategoryPicker` of `stapel-categories-ui` fits;
  without one the form asks for the id as text, a stand-in), the place control (without one, a line of text and no
  coordinates; this library asks no location), the contact step (without one, none). **Where a place is owed** (the
  app's `SellerConfig.place = Required`, the deployment's `placeRequired`, or a server that refused a listing for
  its place) the server takes a point on the map, which only the app's control can give: without `ComposeSlots.place`
  the form shows no text field for the place, says that a place cannot be picked in this app, and does not offer
  publishing. An app that sells on a deployment that asks for places must supply the control. Pictures are picked by the
  app's `LocalStapelImagePicker` and edited by its `ImageEditRenderer` (`LocalListingsImageEditRenderer`, which
  `ListingsSellerBrick` takes from the graph); without them the form offers no adding, or no editing.
- **An edited photo** takes the pick's place as its editor closes (`ComposeIntent.ReplacePhoto`), so publishing waits for it;
  the small copy it is drawn by is made in a scope of the form and follows (`PreviewPhoto`).
- **Leaving:** a form that was asked to close and is not saved yet says so in a banner with a way out
  (`SellerTestTags.LEAVING`). A form that is behind another one says so and offers both ways on
  (`SellerTestTags.BEHIND`). A number is read as it is typed, with a comma or a point and with spaces between thousands;
  anything else, "150.000" in a whole field included, stays in its field with
  the reason under it.
- A field's name, help, options and units go through the app's strings where the server
  names them by key. A listing off the board has "Done" in place of "Publish".
- **After publishing** the listing's page takes the form's place (`navigator.replace`): the answer of a form that was
  left meanwhile moves nothing. A host's `onPublished` that must land wherever the reader is asks
  `navigator.unbound`; so does whatever its `signIn` does once the person is signed in. The form itself follows the
  session and needs no navigation after a sign-in.
- **Own listings** (`MyListingsScreen`): a listing on the board opens its page, any other opens in the form; the menu
  lists what the server allows now (`MyListing.moves`), deleting asks first.
- **Not here (v0):** photos dropped or pasted (`StapelImagePicker.arrivals`), dragging a photo to another place (it moves
  by its menu), the owner's actions on a listing's own page.
