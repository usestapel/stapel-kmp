---
level: minor
modules: [stapel-ui, stapel-ui-glass]
---
The focus ring is drawn only for keyboard-driven focus, never after a mouse, touch or stylus press.

- `stapelFocusRing` drew the ring whenever the element held focus, so clicking a chip, a button or a navigation
  tab in a desktop or web build left a coloured ring around it until focus moved. It now follows the web
  `:focus-visible` rule: the ring shows while the last input was a navigation key (Tab, arrows, D-pad, Enter,
  Space) and hides on the next pointer press. Compose's own input mode cannot decide this (it stays on the
  keyboard mode on desktop and web), so the outermost `StapelTheme` tracks the last modality in one place and
  exposes it as `LocalStapelInputModality` (`StapelInputModality`, `StapelInputModalityState`); every skin ring
  goes through it, and a link's focused colour too. Text inputs keep their ring whenever focused. Without a
  `StapelTheme` the state is a constant keyboard one (the ring shows on focus, as before). New public API in
  `stapel-ui`, hence a minor level.

The ring colour is the theme's `focus-ring` role, which the token source derives from the brand ramp (brand.500 in
light, brand.300 in dark), so a theme generated for another brand has a ring in that brand's colour, and a theme can
still set the role explicitly. The default theme's brand is blue, hence its blue ring. The token generator already
gates the ring at 3:1 against every surface in both modes; every preset passes (lowest 4.92:1, forest light).
