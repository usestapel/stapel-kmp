# stapel-push-ui — module map

## Provides
- `StapelPushOfferHost(offers)` — the one host an app mounts for the install-then-push flow of
  `stapel-push`'s `PushOffers` (bound by `pushModule()`); `InstallOfferDialog(manual, onChoice)` — the
  stateless install sheet; `PushOfferTags`.

## What an app supplies and mounts
- `StapelPushOfferHost(koinInject<PushOffers>())` and `StapelPermissionsHost(permissions)` near the root,
  inside the theme; a `PushRationale` bound to the graph (`permissionsPushRationale(permissions,
  scenario)`): it is the push sheet (without one no push offer is made: the OS prompt would show bare).
- `offers.meaningfulAction()` after the first meaningful act (not at launch).
- Copy overrides under `stapel.push.offer.install.<title|body|manual_body|install|got_it|later|never>`.

## Rules
- The surface is the skin's Dialog slot (sheet on a phone, modal otherwise); no surface of its own.
- Install: the main button opens the browser's install dialog (Chromium), or on iOS Safari closes the
  Share → "Add to Home Screen" steps. "Not now" and back/outside: 7 days quiet; "Don't ask again": for
  good; both per account.
- Push: `PushController.enable()` from the offer — the permissions layer's sheet, then the OS/browser
  prompt from its tap, then the token reported at once.

## Not covered here
- Composable UI tests (rendering the sheet in the foundation skin) — the flow's state table is
  `stapel-push`'s `PushOffersTest`. A real install, the iOS home-screen path and the browser prompt from a
  real tap are device checks.
