---
level: patch
modules: [stapel-push-ui, stapel-push]
---
Upgrade:

- `PushOffers.answer` no longer brings an offer back when its caller is cancelled: the step goes on in the offers' own scope. The `scope` given to `PushOffers` must be the app's (`pushOffersModule()` passes the app scope).

Push offers: the turn-on sheet and the install sheet close on the person's answer. They stayed until the registration, or the browser's install dialog, had ended, and took no tap meanwhile. A person is asked once in a process: the rationale and the turn-on sheet never follow each other, also when `StapelPushOfferHost` leaves the screen while the system's prompt is open. A registration that fails is told by `PushController.state`.

Push: a page that was hidden behind the system's prompt sends one device report on its return, not two.
