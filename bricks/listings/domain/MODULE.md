# stapel-listings — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.listings.api`,
  `stapel.listings.api.model`, `stapel.listings.api.error`. Inputs: `contracts/listings/` (pin to stapel-listings
  0.31.0, contract profile 2, cache plan, ratchet; no overlay). Regenerate with
  `./gradlew :stapel-listings:stapelGenerate`; `stapelGenerateCheck` fails on any drift.
- **Seams:** the wire only through `ListingsApi`. Ports the headless half of `@stapel/listings-react`. The
  seller's half, with the form engine of `@stapel/attributes-react`, is a part of its own (below).

## Hand-written (`src/commonMain/kotlin`)

| Package | What |
|---|---|
| `stapel.listings` | `StapelListings` façade (`listings`, `favourites`) |
| `stapel.listings.model` | `Listing`, `ListingCard` (`ListingCard.of` for a host's rows), `ListingParameter` with `ParameterValue`, `ListingStatus`, `ListingAbsence`, `MeasureUnits` (the unit families of the parameter engine); DTOs never reach screens |
| `stapel.listings.favourite` | `Favourites`: which listings the reader saved, for the whole app |
| `stapel.listings.error` | `ListingsError` with the typed `ListingsErrorReason` |
| `stapel.listings.repo` | `ListingRepository` (`listing`, `refresh`, `absence`, `saved`) |
| `stapel.listings.presentation` | `ListingPresenter` (one listing by address), `FavouritesPresenter` (the saved ones), `HeartsPresenter` (the hearts of a host's own list) |
| `stapel.listings.di` | `listingsModule()` (the only Koin import) |
| `stapel.listings.internal` | DTO ↔ domain mapping, the stored parameters, the read spec |

## The seller's side: a part of its own

An app people sell in adds it; an app that only shows listings carries none of it. It is built on the public API of the
library above, which names nothing of it (`OneWayDependencyTest` in `stapel-listings-ui`).

| Package | What |
|---|---|
| `stapel.listings.seller` | `SellerListings` (create, save, publish, move, delete, own listings, counters), `ListingPhotos` (the photos of one form over the app's `MediaUploader`), `SellerConfig` / `SellerCapabilities` / `SellerOffer`, the seams (`ListingFieldsSource`, `ListingAssistant`, `PublishGate`, `SellerCapabilitiesSource`), gathered in `SellerSetup` |
| `stapel.listings.seller.attributes` | the form engine of a category: `AttributeSchema` (fields, rules, check, wire), `AttributeField`, `AttributeKind`, `AttributeValue`. Only a form needs it; of the library it takes `MeasureUnits` |
| `stapel.listings.seller.presentation` | `ComposePresenter` (a listing being written), `MyListingsPresenter` (the seller's own) |
| `stapel.listings.di.seller` | `listingsSellerModule(config)`, added next to `listingsModule()` |

## Invariants (each has a test)

- A held listing is shown at once and read again. One the server no longer gives is taken off the screen and out
  of the cache; why it is gone is asked for once.
- A listing is held per account, never for the app: what one account may see is not shown to the next.
- Per account, not per workspace: a listing and what was saved belong to the person. The held row (`QuerySpec.local`)
  and the marks in memory both stay through a change of workspace and both go with the account. An app that keeps its
  data per workspace configures nothing for it.
- The answer to a heart pressed under one account never lands in the row another one holds, however late it comes.
- An address that is not an id has no listing, and nothing is asked.
- A status this library does not know, or none, is not "unavailable".
- A parameter's texts are translation keys unless the row says otherwise: the server leaves the flag out for its
  default. The names of a vocabulary and what a seller typed are never keys.
- A parameter that cannot be read, or holds no answer, is left out; one that is withheld says so.
- A heart changes at once. When the server refuses, it goes back to what the server holds, with the error.
- A heart belongs to the account that pressed it. A session that ends before it is sent: the same account signed in
  again has it sent; with nobody or a new guest after it the reader is asked to sign in; with another account it is
  dropped, and says so (`Failed`, code `Favourites.ACCOUNT_CHANGED`). A session without an account id is never taken for
  the same one. An outcome says what the server holds for who asked.
- A heart pressed before the app knows who is signed in (`SessionState.Undetermined`) is asked for nobody. When the
  session is known before it is sent, or after the server refused it, it is dropped with a word of its own (`Failed`,
  code `Favourites.SESSION_UNDETERMINED`): no account changed. With nobody there it asks to sign in.
- A press that was overtaken by a later one on the same listing is not sent again on its own: when the later one was
  done with by the same refusal, the outcome is what the server holds (`Settled`), and the reader presses again.
- Who follows is waited for as long as the session's hooks may take by default (two rounds of
  `SessionConfig.logoutHookTimeout`, and a second); an app that gives its hooks longer may see a sign-in asked for early.
- Presses on one listing are sent one after another, and the last one decides. "Already saved" is a success.
- With nobody signed in nothing is sent. What is known about hearts is forgotten when the account changes.
- **A row's own word** (`ListingCard.favourite`) counts only until the reader first changes (signs in, out or over):
  a list the host still holds may have been read for the previous one, and nothing on a row tells. From then on
  (`Favourites.rowsTrusted`) a heart is empty until the server has said, and `HeartsPresenter` asks about every card
  it was given, at once for those on screen. A host does nothing for it.
- An answer that was on its way when a heart was pressed does not turn it back.
- A listing taken out of the favourites leaves them at once and comes back when the server refuses; one saved
  anywhere else appears.

## The seller's side: invariants (each has a test)

- **Only a member sells.** With nobody or a guest the form and the own listings ask for a sign-in and send nothing.
  Everything is sent as the account that opened the form, or not at all; another account starts with an empty form.
  A session that is unsettled for a moment, or refreshed, changes nothing. A session that ends takes nothing away:
  the form asks to sign in, saves and publishes nothing meanwhile, and goes on as it was when the same account is
  back (an account the session does not name cannot be told to be the same, and starts over).
- **Nothing optional before the deployment answered.** `SellerOffer` = the app's `SellerConfig` narrowed by
  `SellerCapabilities` and by what the app wired (no uploader → no photos; no assistant → no assistance). Until it is
  read the form has no steps of its own to show (`ComposeState.offer == null`).
- **A lost answer is not repeated blindly.** The contract has no keys, so this goes as far as the lists below:
  - "No answer" is every outcome that does not say the write was refused: none came, the answer could not be read
    (a success this client cannot decode), the server failed, or something threw on this side.
  - *create*: a new draft carries a client token in `draft_meta.stapel_compose.token`. After a creation that got no
    answer, the newest drafts are searched for the token before anything is created again; while that search fails
    nothing is created. The draft is remembered for the token, so a save that fails right after still comes back to it.
  - *save*: `PATCH` with whole fields; a repeat changes nothing. After a save without an answer the form counts nothing
    as saved, and the next save or publication writes it again. The answers (`features_draft`, replaced whole by the
    server) are sent only once the category's form is known, the hidden ones left out. The currency is the
    listing's own and is never written by a save: the app's (`SellerConfig.currency`) is given at creation only.
  - *publish*: one attempt at a time, see "One publication".
  - *move*: a conflict, or no answer, is read back; a listing that is where it was asked to be was moved.
  - *delete*: "not found" is deleted.
- **One save at a time, in the order asked for**, started once the form rests (`SellerConfig.autosave`), never for
  an empty form and never by opening a listing. Saves and the publication run in the app's scope: each goes on to its
  answer when the step, the form or the screen that asked for it is gone, so an older one never reaches the server
  after a newer one. A form taken off the screen by anything but its own button is saved once more. A failed save is
  tried again by the next change, by publishing or by closing.
- **Leaving says what is not saved.** `ComposeIntent.Close` saves and leaves only when the server holds everything the
  form holds: its text, its photos, its answers. A publication under way is waited for, never cancelled. When it takes
  longer than five seconds, or cannot be saved, the form stays with its text and says why (`ComposeState.leaving`); it
  still leaves by itself once a slow save is answered. `ComposeIntent.Leave` leaves all the same (a publication goes
  on, and a form whose publication failed is found again) and nothing more is written for that form unless the seller
  comes back to it; `DismissNotices` stays. Without drafts (`drafts = false`)
  nothing can be kept, so a form that holds something always asks.
- **A form for a new listing is done with one listing**: published or closed, it starts over, empty, so a form kept
  on screen (a tab) never writes over the listing it published. A listing opened for editing stays that listing.
- **One listing in two forms** (opened from the list while its form still waits on a tab, or opened again while an older
  save is on its way): one thing at a time is done to a listing (`SellerListings`: opening, saving, moving, deleting,
  publishing), and each form knows which version it holds. A form behind another one writes nothing and publishes
  nothing; it keeps its text and asks (`ComposeState.behind`): `ComposeIntent.TakeNewer` reads the listing anew,
  `ComposeIntent.KeepMine` saves this form's text over it. Two forms of the same version that publish at once publish once.
- **Publishing saves first**, and waits: for photos on their way, for a photo that failed, for a form that could not
  be read, for what is owed. What the server refuses is marked on the part it names (`DraftIssue`), read from its
  verdict on the draft (the description on the description; a word about the answers as a whole names no field
  and is shown as it is); a refusal that names nothing, of a draft without a photo, is about the photos. A listing
  taken off the board or sold is not published from the form (`ComposeState.publishable`): the server refuses
  it, the form saves it, and it is put back from the seller's own listings.
- **A place that is owed is a point on the map** (latitude and longitude): a name alone does not count, because the
  server publishes nothing without the point where it asks for a place. `SellerCapabilities.placeRequired` says so
  up front; a server that refuses a listing for its place makes the place owed from then on. Only the app's own
  control gives a point (`ComposeIntent.SetPlace`); see `ComposeSlots.place` in `stapel-listings-ui`.
- **Photos** go only through the app's `MediaUploader` as the account that added them (`ListingPhotos`); this library
  sends no media itself. An edited photo is on its way from the moment its editor closes, so publishing waits for it;
  the stored one stays the listing's until the edited one is stored; the pick it was made from
  is kept for the next edit. A failed photo is retried only when asked.
- **The form attaches only pictures it uploaded or that the listing already holds.** `SellerListings` gives a
  listing the references this client stored as the same account and the ones the server last answered for that
  listing; anything else (an assistant's answer, a draft's notes, another listing's pictures, a reference handed to
  `ListingPhotos.adopt`) is left out of what is sent. A listing this client has not read is read before it is
  written.
- **The assistant is additive and starts on the seller's action only.** It is asked when the seller adds a photo it
  was not asked about yet, once, or when the seller asks (`ComposeIntent.AssistAgain`). Opening a listing, moving or
  removing a photo, writing, saving and publishing never ask it, and a failure is not retried until the seller
  asks. Publishing stops one that is still at work. It writes only where the seller wrote nothing; its answers to the category's fields are taken only when the
  form accepts them, and never into a field this library cannot draw. It works on a saved draft, so without drafts
  it is not offered.
- **A measure** (`convertible_unit`) is held to its bounds in the base unit of its family (metres for a length),
  converted and rounded as the server does; a refused bound is named in the unit the seller wrote in; an answer
  without a unit is in the base unit. A family this library does not know leaves the bounds to the server.
- **A number that cannot be sent is an error at its field** (`ComposeState.unsent`, `AttributeProblem.Format` or a bound):
  text that is no number, a whole number outside 32 bits (the contract's `int`), a fraction in a whole field, a number
  that is not finite. It stays in the form as typed, holds publishing, and is left out of every save; the other fields go
  on being saved meanwhile. A comma is a decimal point. In the fields of `stapel-listings-ui`
  "150 000" is a hundred and fifty thousand; "150.000" and "1,000" in a whole field are an error, never 150 or 1.
- **Another category** keeps an answer only when it is of the type the new field asks and passes its checks; the rest is
  dropped and counted (`ComposeState.dropped`). A save made before the new category's form is known takes the old answers off
  the listing; the form still holds them. A field without a control keeps only what the opened listing holds under
  that very category; an answer kept unread is read again by a category that can draw its field.
- **A kind this library does not draw** (dates, colours, vocabularies, paths) keeps the answer the listing holds in its
  category through opening, saving and publishing: it is not dropped, not judged, and goes back exactly as stored
  (`AttributeSchema.retain(values, stored)`), unless the field is of another type by now: then it is dropped and counted. It blocks publishing only when the category owes it and the listing holds
  none. A rule it cannot read makes the field such a kind: nothing is offered on a guess.
- **Names are translation keys where the server says so**: a field's name and help unless `translate` is `none`,
  option labels unless `translatable_options` is off; units and yes/no words are looked up and shown as they are
  when nobody translated them. The screen does the looking up.
- **Own listings** show nothing as done before the server said so; one thing at a time per listing. Only the moves
  the app names (`SellerConfig.moves`) are offered and carried out, of those the server allows for a row; nothing is
  deleted where `SellerConfig.delete` is off.

## One publication

What is known of publishing a listing is one state (`Publication`), changed in one place (`Publication.next`) and held
by `SellerListings`, so it outlives the form. Nothing else says "published".

An **attempt** is one press: it stands for the listing as it was last saved and carries a key of its own, made here. The
same attempt sent again keeps its key; a press after the listing was written again is a new attempt. An answer counts
only for the attempt it is to: what is said of an older one changes nothing. The contract has no
place for the key yet, so it is not sent; `SellerListings.send` is where it goes.

| State | Meaning |
|---|---|
| `Idle` | nothing is open |
| `Sent` | asked, and no word yet: on its way, or its answer was lost |
| `Edited` | the same, and the listing was written since: the old text may be out, the saved one is not known to be |
| `Published` | the server took the text last saved; the status says where it stands: waiting for a verdict, on the board, or refused by a moderator already |
| `Refused` | the server refused it |

| Event | `Idle` | `Sent` | `Edited` | `Published` | `Refused` |
|---|---|---|---|---|---|
| a new attempt is sent | `Sent` | `Sent` | `Sent` | `Sent` | `Sent` |
| the server took it | – | `Published` | – | – | – |
| the server refused it | – | `Refused`; `Sent` when it was sent before without an answer | – | – | – |
| never sent: the session was gone | – | as before the press | – | – | – |
| no answer | – | – | – | – | – |
| read, and the publication is proven | – | `Published` | – | – | – |
| read, and it is not | – | – | – | – | – |
| the listing was written, or may have been (a save, a move) | – | `Edited` | – | `Idle` | `Idle` |

A press in `Sent` reads the listing first. Proven: done, nothing is sent. Unreadable: nothing is sent. Otherwise the same
attempt goes again. A press in any other state is a new attempt. How the listing stood right before an attempt is taken
after the app's `PublishGate`, and nothing else is done to the listing between. A press while another form's attempt is on
its way waits for it: when that one is `Published` and nothing was written since, the press is answered with it.

A read **proves** a publication when the listing went to the queue or its review started over; when it was a draft, expired
or archived and now has any status a publication leads to, a quick verdict included; or when status and review stand as they
did, no moderator is at work on it, and the time of its last change moved. The time stops counting for a listing once a
save or a move of it got no answer: the server may still carry that out, and it moves the time as well.

Such a write may also bring an older text back over a newer one, and another device may have written the listing. A read
that finds another text than the server answered last puts every form of the listing behind, as another form's save does:
nothing is published until the seller says whose text stays.

**Guaranteed**
- "Published" is said only when the server confirmed the version of the listing that was saved last, and the form holds
  nothing beyond it. What is typed while a listing is being published is kept, saved, and waits for a publication of its own.
- A draft, expired or archived listing whose publication was carried out is not sent a second time because the answer was
  lost, however quick the verdict and however often the seller presses.
- With two forms of one listing on this device: neither writes over a text it has not shown unless its seller says so,
  and neither says "published" of a text it does not show.
- A press while a publication is under way does nothing, also when the session ended meanwhile and the same seller is back.

**Not guaranteed** (all of it for want of keys in the contract)
- A request the server still carries out when the client, having given up on it, reads: the listing does not show it yet, so
  the next press sends the attempt again (one more review), and a draft being created is created a second time.
- A lost publication of a listing on the board, waiting for a verdict, or refused before, when a moderator's word came before the
  read: the word hides it, so the attempt is sent again (one more review).
- A listing on the board or waiting for a verdict that something else changed after a publication that never arrived (another
  device of the seller, a tool of the staff): the change is taken for the publication, and the seller's text waits in the draft.
- A save the server still carries out when the client had given up on it: it may land on a newer text. The next read for a
  publication finds that; one that lands between that read and the publication is not seen, and its text goes out. Once the
  form is closed nobody reads.
- After a save or a move without an answer, a lost publication of a listing on the board, waiting or refused shows by its
  status and review only: where they stand as before, the attempt is sent again (one more review).
- Two devices editing one draft: the last write wins. A form that saved just now publishes without reading, and then takes what the
  draft holds; one that saved earlier reads first, and says that the listing was changed elsewhere.
- A lost creation after which five or more other drafts were made elsewhere: the token is looked for among the five newest.
- What is remembered lives in memory. After the app was closed a lost publication is not known of, and a lost draft is found
  among the seller's own listings.
- A listing that holds a whole number over 32 bits, stored by another client, cannot be opened here: the contract's client
  cannot read it. The form says so and offers no retry.
- Text the app had no time to save when its process ended.
- An app that wires no `IdGenerator` has no tokens: a creation that got no answer may be repeated.

## Next to the web pair

The same rules as `@stapel/listings-react` and `@stapel/attributes-react` except where this library is stricter or
narrower:

| | Web pair | Here |
|---|---|---|
| Currency of an existing listing | the draft's own | the same |
| Bounds of a measure | left to the server | checked in the base unit before sending |
| Answer of a field without a control | kept when the type is known; dropped for a row without a type | kept in both cases, while the category stays |
| A lost answer to publishing | the next press publishes again | the listing is read first |
| A lost answer to creating | the next save creates again | the draft is found by its token |
| Kinds drawn | every kind of the engine | text, number, yes/no, list, measure, caption; the rest kept, not asked |
| The form | one page | steps |
| Where an assistant starts | the host's choice | only on a photo the seller adds, or when asked |

## Seams left to the app

| Seam | Type | Without it |
|---|---|---|
| The forms of the categories | `ListingFieldsSource` (the app joins its catalogue: `CategoryRepository.fields`) | categories have no fields of their own |
| What the deployment offers | `SellerCapabilitiesSource` | everything the config switches on (`Open`); the contract has no such endpoint |
| Photo storage | `MediaUploader` + `ActiveAccount` (`cdnModule()`) | no photos are asked for |
| Filling the form in | `ListingAssistant` (the app's own service; no contract of this library has one) | no assistance |
| A step before publishing | `PublishGate` (for one, saving the seller's contact options) | publishing asks nobody |
| Tokens of new drafts | `IdGenerator` (`runtimeModule()`) | a creation that got no answer may be repeated |
| The place | `ComposeIntent.SetPlace` from the app's control; this library asks no location | a place that is owed cannot be given, and such a listing is not published |
| Contact options | `ComposeIntent.ContactsAnswered` from the app's step; a listing holds none | — |

## What the host overrides

- The transport, the cache, the clock and the session come from the app's graph; the library binds none of them.
- Without Koin: `StapelListings(api, cache, sessions, clock, scope)`, and for the seller's side
  `SellerListings(listings, sessions, clock, scope, SellerSetup(…))` (the app's scope), one per app; then the presenters by constructor.

## Not here (v0)

- The public board, stock (`countable`), automatic republishing, a listing's language: generated, nothing hand-written.
- Fields of the kinds `date`, `hex_color`, `hierarchical_select`, `ref_*`, `group`, and numbers checked against a
  vocabulary: kept, not asked (see above).
- Why a moderator rejected a listing: the contract does not say.
- How many photos, how many drafts a deployment allows: the contract does not say (`SellerCapabilitiesSource`).
- How many saved listings there are: the answer counts its page only.
- The names of a stored path of options (`hierarchical_select`): the row keeps codes without names, so the codes
  are shown.
- The precision of a date parameter: the row keeps a moment only, so a day is shown.
