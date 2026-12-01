# stapel-ui-glass — seams and invariants

- **Provides:** `GlassSkin` (`StapelSkin by FoundationSkin`), `GlassChrome` (its `SkinChrome`, returned
  for `SkinChromeKey`), `LocalGlassBackdrop`, `GlassDefaults`.
- **No Material** (not on `gradle/material-allowed.txt`); colours only from `StapelTheme.colors`.
- **Glass is chrome, never content.** Slots overridden: `NavigationBar`, `IconButton` (glass), and the
  shapes of two controls: `Toggle` (a switch is a pill track with a sliding thumb; checkbox and radio are
  the foundation's) and `Tabs` (a width-sharing segmented control is one pill with a sliding tinted
  thumb; underlined, scrolling and icon tabs are the foundation's). Rows, cards,
  sheets, dialogs and fields are the foundation bodies. A new glass slot must also draw its opaque
  form: no backdrop (`LocalGlassBackdrop` null), inside the captured content, or no platform support.
- **One capture per host:** `GlassChrome.Host` remembers one `GlassBackdrop`, provides it, and hands the
  capture modifier for the content area. Chrome composed inside that content samples nothing and is
  drawn opaque (stapel-glass refuses self-sampling).
- **Navigation island:** destinations are `GlassDefaults.ItemWidth` wide, the gestures live on the row
  (tap by position; long press, drag, select on release), each destination carries its semantics
  (`Role.Tab`, selected, label as text, a click action) without a pointer handler of its own. The
  magnifier samples an unseen, accent-tinted copy of the glyphs — not the content under the island.
  It appears only with full glass support; under reduce motion the tap flourish is skipped.
- **Proven by:** `GlassSkinTest` — the skin contract (`assertSkinContract(GlassSkin)`), island width
  and tap, long-press drag selecting on release, pixels of the island over striped content.
- **Not here yet:** a glass top bar and text field; a separate action island beside the
  tabs (`NavigationSpec` has no field for it); a navigation rail (the foundation rail is used);
  screenshot baselines (the gallery records Material 3 and Foundation only).
