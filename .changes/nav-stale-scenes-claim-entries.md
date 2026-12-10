---
level: patch
modules: [stapel-navigation-compose]
---
The shown screen is drawn after a tab switch or a pop to the root, also where scene transitions take no time.

- The engine's display (Navigation 3 1.2.0) draws each entry in one scene, and the scenes it knows claim entries
  in z-order. It forgets the scenes it no longer shows only after it has observed a running transition; a
  transition that takes no time (desktop and web, animations turned off) settles within a frame, so every scene
  it had shown kept claiming its entries. Push, back, another tab, back to the tab, the same push, back: an old
  scene holding the tab root sorted before the shown one, claimed the root, and the content area stayed blank
  while the stack was right (`[tab root]`). Selecting the current tab from two screens deep did the same, and on a
  wide window the list pane went blank. A scene now claims entries only while the shown stack is the one it was
  computed from; overlays are unchanged. No API change.
