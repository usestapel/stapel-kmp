---
level: patch
modules: [stapel-navigation-compose]
---
Navigation: a browser back right after in-app pushes made before the display had drawn them (two
addresses typed a task apart, then back) was swallowed on wasm: the back channel reached no enabled
navigation-event handler, and the browser history went forward again. The back channel now pops the
navigator itself while no handler is enabled (as it already did without a dispatcher); with an enabled
handler (a `NavBackInterceptor`, a sheet, the display) it dispatches as before.
