# stapel-listings-seller-ui — seams and invariants

The seller's screens, a part of the `listings` brick, built on the public API of `stapel-listings-ui`, which names nothing of it.

- **Material-free:** only `stapel-ui` wrappers and slots; Material reaches tests only.
- **What the host overrides:** `ListingsSellerBrick(signIn, config, slots, onPublished, screens)`, installed next to
  `ListingsBrick`; photos are drawn by what `ListingsBrick(images)` was given. `ListingsSellerScreens` is the override table.
- **Navigation:** `listingsSellerNavContribution`: `listings.compose` (`/new`, a listing is edited at `/new?id=<id>`) and
  `listings.mine`, equal to the web manifest (`SellerWebParityTest`). Both need a session. The ids are the brick's, not the
  part's.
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
- **A field answered from a vocabulary** opens its terms in a sheet on a phone, and in a list under the field, as wide as
  the field, on anything wider; both have a search field. Nothing found is said, and nothing can be added that the
  vocabulary has not (as on the web). Why its answer went, or why its list is not there, stands under the field.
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
