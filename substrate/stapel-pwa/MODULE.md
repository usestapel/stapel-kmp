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
  over and the page reloads on `controllerchange`, or after 3 s without one. Chromium stops the running
  worker to activate the new one; a request of the page reaching it at that moment restarts it, and the
  activation then waits until that worker idles (indefinitely while DevTools is attached). The reload
  releases that in some runs, not all: with requests in flight as the switch starts the sample's check
  (`PWA_BUSY_ROUND=1`) still fails in about half its runs. Nothing reloads without that call.
- **Push:** `subscribePush` needs a registered worker, the Push API and the notifications permission (asked
  through the permissions layer first: `NotPermitted` otherwise); an existing subscription is returned as
  is. The worker's `push` handler shows stapel-notifications' `{title, body, data}` (and FCM's
  `{notification, data}`); a click opens `data.url` when it is same-origin, else the start page.
  **Contract gap:** stapel-notifications' `POST /notifications/api/v1/devices/` takes `{token, platform,
  device_id, session_id}` where `token` is an FCM token; a Web Push subscription is an endpoint plus
  `p256dh` and `auth` keys, there is no VAPID public key endpoint and the backend delivers through FCM only.
  A subscription therefore has nowhere to go yet; this library does not register it.
- **Tests:** `BrowserPwaTest` (Chrome, a stand-in page script: states, the install answer, applying only a
  waiting build, push without a worker, the subscription JSON). The generated files and the real worker are
  checked by the web apps' Playwright smokes. Firefox and Safari, a real install and iOS are not run.
