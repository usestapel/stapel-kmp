---
level: minor
modules: [stapel-pwa, stapel-web-gradle-plugin]
---
The installable web app.

- web Gradle plugin: `stapelPwa { enabled; name; shortName; description; themeColor; backgroundColor; icon;
  lang; offlineTitle; offlineBody; offlineRetry }` (off by default; colours required when on). The
  production distribution gains `manifest.webmanifest`, `icons/` (180, 192, 512, maskable), `offline.html`,
  `pwa.js` and `sw.js` (precache of the whole build named by its content hash, the offline page for failed
  navigations, a waiting new build, push display and notification-click routing), linked from `index.html`.
  The repository's `stapel.web-app` convention shares the generator; showcase/web turns it on.
- pwa (new): `StapelPwa` / `platformPwa()` — `install: StateFlow<PwaInstall>` (`Installed`, `Prompt`,
  `IosManual`, `Unsupported`), `requestInstall(): InstallOutcome`, `update: StateFlow<PwaUpdate>`,
  `applyUpdate()`, `checkForUpdate()`, `subscribePush(applicationServerKey): PushSubscribeResult`,
  `currentPushSubscription()`, `unsubscribePush()`; `StapelPwa.None` off the web.
