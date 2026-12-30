# stapel-listings — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.listings.api`,
  `stapel.listings.api.model`, `stapel.listings.api.error`. Inputs: `contracts/listings/` (pin to stapel-listings
  0.31.0, contract profile 2, cache plan, ratchet; no overlay). Regenerate with
  `./gradlew :stapel-listings:stapelGenerate`; `stapelGenerateCheck` fails on any drift.
- **Seams:** the wire only through `ListingsApi`. Ports the headless half of `@stapel/listings-react`. The
  seller's half, with the form engine of `@stapel/attributes-react`, is the part `stapel-listings-seller`
  (`bricks/listings/parts/seller`), built on the public API of this library, which knows nothing of it.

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

## What the host overrides

- The transport, the cache, the clock and the session come from the app's graph; the library binds none of them.
- Without Koin: `StapelListings(api, cache, sessions, clock, scope)`; then the presenters by constructor.

## Not here (v0)

- The public board, stock (`countable`), automatic republishing, a listing's language: generated, nothing hand-written.
- How many saved listings there are: the answer counts its page only.
- The names of a stored path of options (`hierarchical_select`): the row keeps codes without names, so the codes
  are shown.
- The precision of a date parameter: the row keeps a moment only, so a day is shown.
