---
level: minor
modules: [stapel-ui-glass, stapel-ui, stapel-shell, stapel-glass]
---
New `stapel-ui-glass`: the glass skin (a floating navigation island with a magnifier, round glass icon
buttons). `stapel-ui` gains the chrome seam a skin answers through `SkinChromeKey` (`SkinChrome`,
`LocalStapelBottomChromeInset`); `stapel-shell` lays a floating bar over the content when the skin asks
for it; `StapelPage` and `LoadList` keep the bar's room clear. `GlassStyle.underlay` in `stapel-glass`.
