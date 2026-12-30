---
level: patch
modules: [stapel-push-ui, stapel-push]
---
Upgrade:

- `PushOffers.answer` no longer brings an offer back when its caller is cancelled: the step goes on in the offers' own scope. The `scope` given to `PushOffers` must be the app's and on the main dispatcher (`pushOffersModule()` does both): a `PushRationale` of your own is called there.
- The step ends with its account's session. A sign-out or another account while the rationale is open cancels `PushRationale.explain()`: take your own sheet down on cancellation.
- A desktop app, and a JVM test, that resolves `PushOffers` needs a main dispatcher: `kotlinx-coroutines-swing`, or test dispatchers.

Push offers: the turn-on sheet and the install sheet close on the person's answer. They stayed until the registration, or the browser's install dialog, had ended, and took no tap meanwhile. A person is asked about push once in a process (a silence of the OS may bring the offer back, three times at most): the rationale and the turn-on sheet never follow each other, also when `StapelPushOfferHost` leaves the screen while the system's prompt is open. A registration that fails is told by `PushController.state`.

Push: a page that was hidden behind the system's prompt sends one device report on its return, not two. `enable()` returns the person's answer also when a later query met a silent OS.

Push: a session end that was cut off just as it began (the hook budget ran out, another account signed in) could leave the controller locked until the app restarted: the next account was never asked, and `enable()`, `disable()` and every report hung.
