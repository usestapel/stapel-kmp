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
- **Idempotent by default, without server keys** (the contract has none):
  - "No answer" is every outcome that does not say the write was refused: none came, the answer could not be read
    (a success this client cannot decode), or the server failed.
  - *create*: a new draft carries a client token in `draft_meta.stapel_compose.token`. After a creation that got no
    answer, the newest drafts are searched for the token before anything is created again; while that search fails
    nothing is created. The draft that is found is remembered for the token, so a save that fails right after still
    comes back to it, however many drafts were made since.
  - *save*: `PATCH` with whole fields; a repeat changes nothing. The answers (`features_draft`, replaced whole by the
    server) are sent only once the category's form is known, the hidden ones left out. The currency is the
    listing's own and is never written by a save: the app's (`SellerConfig.currency`) is given at creation only.
  - *publish*: how the listing stood (status, time of its last change) is taken right before the publication, from
    the answer of the form's own save or by reading the listing, and the form holds its saves meanwhile. After no
    answer the listing is read: a publication that happened counts as done. While the listing cannot be read the
    publication stays open (`SellerListings.settle`) and nothing is asked again on a guess: the next press reads
    first, before the form writes anything. It stays open too when whoever asked was gone before the answer. A press
    while a publication is on its way does nothing, also when the session ended meanwhile and the same seller is back.
    **Guaranteed**: a listing that was not on its way to the board (a draft, a rejected, expired or archived one)
    is published once and sent to the moderators once when the answer was lost after the server had carried the
    publication out, also when it is published before it was ever saved (`drafts = false`).
    **Not guaranteed** (the contract has no key for a creation or a publication):
    - A request the server is still carrying out when the client, having given up on it, reads: the listing does not
      show the publication yet, so the next press sends a second one, one more review of the same listing; and the
      draft is not there yet, so the next save makes a second draft.
    - A listing that already is on the board or waiting for a verdict, published again: being there proves nothing,
      so a lost answer is told from the time of the listing's last change alone. If anything else changed the listing
      in the same moment (another device of the seller, a moderator), a publication that did not happen is taken for
      done, and the seller's changes wait in the draft until the next publication.
    - A lost creation after which more than four other drafts were made elsewhere before the form asks again: the
      token is looked for among the five newest drafts only.
    - What is remembered lives in memory: after the app was closed a form that got no answer is not come back to, and
      what the server made of it is found among the seller's own listings.
    - An app that wires no `IdGenerator` has no token: a creation that got no answer may be repeated.
  - *move*: a conflict, or no answer, is read back; a listing that is where it was asked to be was moved.
  - *delete*: "not found" is deleted.
- **One save at a time, in the order asked for**, started once the form rests (`SellerConfig.autosave`), never for
  an empty form. A save runs to its answer also when the step that asked for it was left, so an older one never
  reaches the server after a newer one; publishing waits for the last. A failed save is tried again by the next
  change or by publishing. Closing waits for the save a bounded time and then leaves; the save goes on.
- **A form for a new listing is done with one listing**: published or closed, it starts over, empty, so a form kept
  on screen (a tab) never writes over the listing it published. A listing opened for editing stays that listing.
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
  sends no media itself. An edited photo replaces the stored one only once it is stored; the pick it was made from
  is kept for the next edit. A failed photo is retried only when asked.
- **The form attaches only pictures it uploaded or that the listing already holds.** `SellerListings` gives a
  listing the references this client stored as the same account and the ones the server last answered for that
  listing; anything else (an assistant's answer, a draft's notes, another listing's pictures, a reference handed to
  `ListingPhotos.adopt`) is left out of what is sent. A listing this client has not read is read before it is
  written.
- **The assistant is additive and starts on the seller's action only.** It is asked when the seller adds a photo it
  was not asked about yet, once, or when the seller asks (`ComposeIntent.AssistAgain`). Opening a listing, moving or
  removing a photo, writing, saving and publishing never ask it, and a failure is not retried until the seller
  asks. It writes only where the seller wrote nothing; its answers to the category's fields are taken only when the
  form accepts them, and never into a field this library cannot draw. It works on a saved draft, so without drafts
  it is not offered.
- **A measure** (`convertible_unit`) is held to its bounds in the base unit of its family (metres for a length),
  converted and rounded as the server does; a refused bound is named in the unit the seller wrote in; an answer
  without a unit is in the base unit. A family this library does not know leaves the bounds to the server.
- **Another category** keeps the answers its form takes and counts the rest (`ComposeState.dropped`).
- **A kind this library does not draw** (dates, colours, vocabularies, paths) keeps the answer the draft holds,
  whatever it is, through opening, saving and publishing: it is not dropped, not judged, and goes back exactly as
  stored (`AttributeSchema.untouched`). It blocks publishing only when the category owes it and the listing holds
  none. A rule it cannot read makes the field such a kind: nothing is offered on a guess.
- **Names are translation keys where the server says so**: a field's name and help unless `translate` is `none`,
  option labels unless `translatable_options` is off; units and yes/no words are looked up and shown as they are
  when nobody translated them. The screen does the looking up.
- **Own listings** show nothing as done before the server said so; one thing at a time per listing. Only the moves
  the app names (`SellerConfig.moves`) are offered and carried out, of those the server allows for a row; nothing is
  deleted where `SellerConfig.delete` is off.

## Next to the web pair

The same rules as `@stapel/listings-react` and `@stapel/attributes-react` except where this library is stricter or
narrower:

| | Web pair | Here |
|---|---|---|
| Currency of an existing listing | the draft's own | the same |
| Bounds of a measure | left to the server | checked in the base unit before sending |
| Answer of a field without a control | kept when the type is known; dropped for a row without a type | kept in both cases |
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
  `SellerListings(listings, sessions, clock, SellerSetup(…))`, one per app; then the presenters by constructor.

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
