# stapel-ui-glass

The glass skin for Stapel UI: chrome is backdrop glass (`stapel-glass`), content stays flat.

```kotlin
StapelTheme(skin = GlassSkin, tokens = AppTokens) { StapelShell(config) }
```

- **Navigation bar** — a floating island as wide as its destinations. A neutral oval slides to the
  selected one; dragging along the island (or a long press) raises an oval magnifier that follows the finger
  and selects on release. In the app shell the island stays at every width, in two panes over the list pane;
  `ShellConfig(wideLayout = …)` picks `WideLayout.FullScreen` (one full-width screen) or `WideLayout.SidePanel`
  instead.
- **Icon buttons** — round glass discs with a soft ring.
- **Switch and segmented control** — pill shapes with a sliding thumb.
- Everything else is the Material-free foundation skin.

The app shell lays the island over the content and screens keep its room clear (`StapelPage` and
`LoadList` do so on their own). Where the platform cannot draw the effect (Android below 12) the same
shapes are opaque. An app that prefers Material uses `stapel-ui-material3` instead and never pulls
this module.
