---
level: patch
modules: [stapel-web-gradle-plugin, stapel-pwa]
---
Applying a waiting build reloads the page after 3 s without `controllerchange`.

- Chromium stops the running worker to activate the new one; a request of the page reaching it at that moment
  restarts it, and the activation waits until that worker idles (indefinitely while DevTools is attached:
  the sample PWA check's occasional failure). The reload releases it in some runs, not all.
- The shop sample's PWA check bounds its wait after the reload (it hung when the switch was held), and
  `PWA_BUSY_ROUND=1` adds a round with the page's requests in flight as the switch starts, which reproduces
  the hold in about half the runs.
