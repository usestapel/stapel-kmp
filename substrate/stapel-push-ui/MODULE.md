# stapel-push-ui — module map

## Provides
- `PushOffers` (+ `PushOffer`, `OfferChoice`): the install-then-push flow (design §3), the same state
  table as `@stapel/pwa`'s; `di.pushOffersModule(installFirst)` binds it next to `stapel-push`'s
  `pushModule()` (its `PushController`, `PushStore`, `PushOfferStore`; the page's `StapelPwa`, else
  `platformPwa()`).
- `StapelPushOfferHost(offers)` — the one host an app mounts; `InstallOfferDialog(manual, onChoice)` and
  `TurnOnOfferDialog(onChoice)` — the stateless sheets; `PushOfferTags`; `PushUiEvents.OfferAnswered`
  (`offer` = `install` | `install_manual` | `push`, `choice` = `accept` | `got_it` | `later` | `never`).

## The state table (`PushOffersTest`)
| Where | What is offered |
|---|---|
| Installed web app (launched from the home screen) | the push offer at once |
| Tab with the browser's install dialog, `installFirst` (default: an Android browser) | after the first meaningful action: install; declined or unavailable → the push offer (web push works in an Android tab) |
| Same, `installFirst = false` (desktop browsers; an app that offers its native build, so nobody gets every push twice) | after the first meaningful action: the push offer |
| iOS Safari tab | after the first meaningful action: only the Share → "Add to Home Screen" steps |
| Any other browser, native apps | after the first meaningful action: the push offer |

The push offer is `Push` while the permission is not yet asked — `PushController.enable()`, whose first
step is the bound `PushRationale` sheet (`permissionsPushRationale`); without one no push offer is made —
and `TurnOn` when the OS already allows notifications: this module's own sheet, and only its tap calls
`enable()`. It is made only while it helps: the provider is ready, push is not already on and allowed, no OS
refusal, and the account did not turn push off (`PushRecord.optedOut`, set by `PushController.disable()`):
after that only the person's own switch in the settings turns it back on (`enable()` from a tap).

While the OS does not say where the permission stands (`PushState.permissionKnown` false) nothing new is offered.
A silence after the tap is not a "not now": the offer comes back when the OS answers, three times per account in a process. A `PushRationale`
of the app's own that answers `false` is always "not now"; `permissionsPushRationale` tells the two apart.

## What an app supplies and mounts
- `pushOffersModule()` with `pushModule()`; `StapelPushOfferHost(koinInject<PushOffers>())` and
  `StapelPermissionsHost(permissions)` near the root, inside the theme; a `PushRationale` bound to the
  graph.
- `offers.meaningfulAction()` after the first meaningful act (not at launch).
- Copy overrides under `stapel.push.offer.install.<title|body|manual_body|install|got_it|later|never>` and
  `stapel.push.offer.turn_on.<title|body|turn_on|later|never>`.

## Rules
- The surface is the skin's Dialog slot (sheet on a phone, modal otherwise); no surface of its own.
- One question about push to a person per process: a sheet closes on its answer, not when the install dialog or
  the registration has ended, and nothing else is offered while the step runs. An answered push offer does not
  come back: the rationale and the turn-on sheet never follow each other. Two things may still follow: the push
  offer after the install sheet (another question), and the push offer again after a silence of the OS, at most
  three times per account.
- The step runs in `PushOffers`' scope (the app's, on the main dispatcher): a host that leaves neither cancels it
  nor asks again. It is its account's: a sign-out or another account cancels it, the rationale goes, and nothing
  is remembered or registered for either. A registration that fails is told by `PushController.state`.
- A rationale that throws counts as answered; one that is cancelled leaves the offer due for the next time the
  host is composed.
- "Not now" (also back, an outside tap, "not now" inside the rationale, iOS's "got it"): 7 days quiet;
  "Don't ask again": for good; both per account and shared by `Push` and `TurnOn`.

## Tests
- `PushOffersTest` (every target): the state table, the latch, answers per account across processes, the
  opt-out, the turn-on sheet, a step that goes on without its caller, fails, or loses its account.
- `OneQuestionTest` (skiko): both hosts, the permissions layer, the controller and the offers as an app
  assembles them: one sheet, one system prompt, then nothing, also when the push host leaves meanwhile; a sign-out
  takes the rationale down and frees the permissions layer for other requests.
- `PushOfferHostTest` (skiko: desktop, iOS simulator, browser): the push step is not cancelled while the
  rationale is open, the three buttons and their events, dismissal, iOS's "got it", nothing turned on
  before the turn-on tap, Russian at 200 % text.
- Stories: `showcase/stories/push` (the install sheet, the iOS steps, the turn-on sheet; phone, wide, ru).

## Not covered here
- A real install prompt, the iOS home-screen path and the browser's permission prompt from a real tap are
  device checks.
