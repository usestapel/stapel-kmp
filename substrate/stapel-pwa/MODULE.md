# stapel-pwa — seams and invariants

- **Provides:** `StapelPwa` (`install: StateFlow<PwaInstall>`, `update: StateFlow<PwaUpdate>`,
  `requestInstall(): InstallOutcome`, `applyUpdate()`, `checkForUpdate()`, `subscribePush(key)`,
  `currentPushSubscription()`, `unsubscribePush()`), `StapelPwa.None`, `platformPwa()`, `WebPushSubscription`,
  `PushSubscribeResult`.
- **The page script owns the browser events.** `beforeinstallprompt` fires before a Wasm app has started, so
  the generated `pwa.js` (loaded by `index.html` before the app) stashes it, registers `sw.js` and exposes
  `globalThis.__stapelPwa`; this artifact only reads and drives it. Without that object (a page built
  without `stapelPwa`) `platformPwa()` is `StapelPwa.None`.
- **Install:** `Installed` in standalone display mode; `Prompt` once Chromium offered (the prompt is shown
  from a tap: `requestInstall()`); `IosManual` on iOS Safari (no API: the app shows Share → Add to Home
  Screen); `Unsupported` otherwise, also after a dismissal until the browser offers again.
- **Update:** a new build has a new `sw.js` (its precache is named by the hash of the distribution), which
  installs beside the running one and waits: `update` becomes `Waiting`. `applyUpdate()` tells it to take
  over and the page reloads on `controllerchange`. Nothing reloads without that call.
  **Workaround for Chromium:** it stops the running worker to activate the new one; a page's request queued
  at that moment starts the old worker again, and the new one then keeps waiting until a navigation inside
  the scope. After 0.5 s without the switch the page script makes that navigation in a hidden frame
  (`offline.html`), again every 0.5 s, and reloads the page itself after 10 s if nothing helped. A worker that
  leaves requests to the browser is held the same way: it only spares the reload the hang. The frame
  can go when the sample check's round with requests in flight (`samples/shop-mobile/webApp/scripts/
  pwa-check.mjs`) passes repeatedly in Chromium without it.
- **Push:** `subscribePush` needs a registered worker, the Push API and the notifications permission (asked
  through the permissions layer first: `NotPermitted` otherwise); an existing subscription is returned as
  is. The worker's `push` handler always shows stapel-notifications' `{title, body, data}` (and FCM's
  `{notification, data, fcmOptions}`), also with the app in front (iOS ends a subscription whose pushes are
  not shown; there is no in-app-only mode), and posts it to the app's windows (`stapel.push`), where the
  push provider turns it into `Received(foreground = page visible)`: an app that shows its own banner for
  those duplicates the system notification. The backend delivers through FCM: the token it registers is an
  FCM web token minted on this page's worker (`stapel-push-firebase`'s `webFirebasePushProvider`), not this
  raw subscription, which this library does not register.
- **The notification tap** (the generated `sw.js` and `pwa.js`; one contract with `@stapel/pwa`, message
  types `stapel.push.open` / `stapel.push.opened` / `stapel.push.ready`). A tap spends the click's single
  window interaction exactly once (Chromium's `focus()` and `openWindow()` share it; Firefox allows it only
  about a second after the click), and the worker never waits on a timer:
  1. The target is `data.url`, else FCM's link, else `click_action`, else the start page, and only when it
     is same-origin and inside the worker's scope.
  2. A window already on it, else a window the worker controls (the focused one first), is focused; the
     route `{tap, client, url, at, id, here}` is kept (one per window, the newest tap's), then posted
     (`stapel.push.open` with `here` = the window is already on the URL, and the tap's data, title and
     body). At rest a route holds no notification content, only its URL and the notification id, so a
     route replayed on `stapel.push.ready` carries `data` = `notification_id` and `url` only (not the
     push's other data keys), with an empty title and body.
  3. With no such window, a window is opened on the URL and the route is kept for it.
  4. Never `openWindow` or `navigate` after a focus.
  The page script, installed whenever the app is built with `stapelPwa`, checks origin and scope again,
  takes each tap id once, hands the route to the app's router (`__stapelPwa.onPushOpen`, set by a ready push
  provider: the tap becomes `PushEvent.Opened` with the checked URL, routed through the app's
  `PushLinkOpener`; `here` is the page's own answer, the URL equal to `location.href` when the route
  reaches the router, and information only: without `WebHistory` the address does not follow the app's
  screen, so the link is always opened and the navigator ignores a link whose screen is on top), holds it up to 10 s while the app is still starting, answers `stapel.push.opened`, and
  navigates to the URL itself only when no router took it (not when already there). It posts
  `stapel.push.ready` on start and on `controllerchange`: the worker replies with the route kept for that
  window (or the newest one when the window it was meant for is gone) — a window opened by the tap, or one
  that was mid-navigation, gets its route and the app emits `Opened` (the feed row is marked read). Routes
  live 30 s, at most 8, in Cache Storage (`stapel-push`; expired ones are dropped on activate), in memory
  without it; `stapel.push.ready` is answered only to a window inside the worker's scope. Tests: `ServiceWorkerTest`
  (the single allowance modelled: a second focus, open or navigate is refused) and `PageScriptTest`.
- **An installed iOS web app** (added to the home screen) has storage of its own, separate from Safari's:
  its own push subscription, its own `stapel-push` record and its own routes. Nothing is shared with the
  Safari tab of the same site, so the two never contradict each other.
- **Tests:** `BrowserPwaTest` (Chrome, a stand-in page script: states, the install answer, applying only a
  waiting build, push without a worker, the subscription JSON). The generated files and the real worker are
  checked by the web apps' Playwright smokes. Firefox and Safari, a real install and iOS are not run.
