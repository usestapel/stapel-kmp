# stapel-listings — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.listings.api`,
  `stapel.listings.api.model`, `stapel.listings.api.error`. Inputs: `contracts/listings/` (pin to stapel-listings
  0.31.0, contract profile 2, cache plan, ratchet; no overlay). Regenerate with
  `./gradlew :stapel-listings:stapelGenerate`; `stapelGenerateCheck` fails on any drift.
- **Seams:** the wire only through `ListingsApi`. Ports the headless half of `@stapel/listings-react`, the buyer's and
  the seller's, and the form engine of `@stapel/attributes-react` (`stapel.listings.attributes`).

## Hand-written (`src/commonMain/kotlin`)

| Package | What |
|---|---|
| `stapel.listings` | `StapelListings` façade (`listings`, `favourites`, `seller`) |
| `stapel.listings.model` | `Listing`, `ListingCard` (`ListingCard.of` for a host's rows), `ListingParameter` with `ParameterValue`, `ListingStatus`, `ListingAbsence`; DTOs never reach screens |
| `stapel.listings.favourite` | `Favourites`: which listings the reader saved, for the whole app |
| `stapel.listings.error` | `ListingsError` with the typed `ListingsErrorReason` |
| `stapel.listings.repo` | `ListingRepository` (`listing`, `refresh`, `absence`, `saved`) |
| `stapel.listings.presentation` | `ListingPresenter` (one listing by address), `FavouritesPresenter` (the saved ones), `HeartsPresenter` (the hearts of a host's own list), `ComposePresenter` (a listing being written), `MyListingsPresenter` (the seller's own) |
| `stapel.listings.seller` | `SellerListings` (create, save, publish, move, delete, own listings, counters), `ListingPhotos` (the photos of one form over the app's `MediaUploader`), `SellerConfig` / `SellerCapabilities` / `SellerOffer`, the seams (`ListingFieldsSource`, `ListingAssistant`, `PublishGate`, `SellerCapabilitiesSource`) |
| `stapel.listings.attributes` | the form engine of a category: `AttributeSchema` (fields, rules, check, wire), `AttributeField`, `AttributeKind`, `AttributeValue`. Self-contained: it imports nothing of this library but JSON |
| `stapel.listings.di` | `listingsModule()` (the only Koin import) |
| `stapel.listings.internal` | DTO ↔ domain mapping, the stored parameters, units of measure, the read spec |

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
  A session that is unsettled for a moment, or refreshed, changes nothing.
- **Nothing optional before the deployment answered.** `SellerOffer` = the app's `SellerConfig` narrowed by
  `SellerCapabilities` and by what the app wired (no uploader → no photos; no assistant → no assistance). Until it is
  read the form has no steps of its own to show (`ComposeState.offer == null`).
- **Idempotent by default, without server keys** (the contract has none):
  - *create*: a new draft carries a client token in `draft_meta.stapel_compose.token`. After a creation that got no
    answer, the newest drafts are searched for the token before anything is created again; while that search fails
    nothing is created.
  - *save*: `PATCH` with whole fields; a repeat changes nothing. The answers (`features_draft`, replaced whole by the
    server) are sent only once the category's form is known, the hidden ones left out.
  - *publish*: after no answer the listing is read; one that left a draft for the board or the queue is published.
  - *move*: a conflict, or no answer, is read back; a listing that is where it was asked to be was moved.
  - *delete*: "not found" is deleted.
- **One save at a time**, started once the form rests (`SellerConfig.autosave`), never for an empty form. A failed
  save is tried again by the next change or by publishing.
- **Publishing saves first**, and waits: for photos on their way, for a photo that failed, for a form that could not
  be read, for what is owed. What the server refuses is marked on the part it names (`DraftIssue`), read from its
  verdict on the draft; a refusal that names nothing, of a draft without a photo, is about the photos.
- **Photos** go only through the app's `MediaUploader` as the account that added them (`ListingPhotos`); this library
  sends no media itself. An edited photo replaces the stored one only once it is stored; the pick it was made from
  is kept for the next edit. A failed photo is retried only when asked.
- **The assistant is additive.** It is asked once per set of stored photos; neither its own words nor the seller's
  typing ask it again, and a failure is not retried until the seller asks. It writes only where the seller wrote
  nothing; its answers to the category's fields are taken only when the form accepts them.
- **Another category** keeps the answers its form takes and counts the rest (`ComposeState.dropped`).
- **A kind this library does not draw** (dates, colours, vocabularies, paths) keeps the answer the draft holds and
  blocks publishing only when the category owes it. A rule it cannot read makes the field such a kind: nothing is
  offered on a guess.
- **Own listings** show nothing as done before the server said so; one thing at a time per listing.

## Seams left to the app

| Seam | Type | Without it |
|---|---|---|
| The forms of the categories | `ListingFieldsSource` (the app joins its catalogue: `CategoryRepository.fields`) | categories have no fields of their own |
| What the deployment offers | `SellerCapabilitiesSource` | everything the config switches on (`Open`); the contract has no such endpoint |
| Photo storage | `MediaUploader` + `ActiveAccount` (`cdnModule()`) | no photos are asked for |
| Filling the form in | `ListingAssistant` (the app's own service; no contract of this library has one) | no assistance |
| A step before publishing | `PublishGate` (for one, saving the seller's contact options) | publishing asks nobody |
| Tokens of new drafts | `IdGenerator` (`runtimeModule()`) | a creation that got no answer may be repeated |
| The place | `ComposeIntent.SetPlace` from the app's control; this library asks no location | — |
| Contact options | `ComposeIntent.ContactsAnswered` from the app's step; a listing holds none | — |

## What the host overrides

- The transport, the cache, the clock and the session come from the app's graph; the library binds none of them.
- Without Koin: `StapelListings(api, cache, sessions, clock, scope, SellerSetup(…))`, then the presenters by constructor.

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
