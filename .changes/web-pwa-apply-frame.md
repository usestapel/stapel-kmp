---
level: patch
modules: [stapel-web-gradle-plugin, stapel-pwa]
---
Applying a waiting build switches when the page's own requests restart the old worker (a Chromium workaround).

- Until `controllerchange` the page script navigates a hidden frame to `offline.html` every 0.5 s, which makes
  Chromium finish the switch, instead of reloading the page through the old worker after 3 s (late, and never
  loading with DevTools attached). A reload after 10 s remains as the last resort.
- The shop sample's PWA check always runs the round with requests in flight as the switch starts.
