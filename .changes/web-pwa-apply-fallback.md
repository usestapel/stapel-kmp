---
level: patch
modules: [stapel-web-gradle-plugin, stapel-pwa]
---
Applying a waiting build no longer hangs when the page is busy.

- Chromium stops the running worker to activate the new one; a request of the page reaching it at that moment
  restarted it and held the activation until that worker idled (never while DevTools is attached). The page
  script now reloads after 3 s without `controllerchange`, and the navigation releases the activation.
- The shop sample's PWA check applies an update twice: on a quiet page and with the page's own requests in
  flight as the switch starts.
