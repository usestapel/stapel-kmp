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
  drawn opaque (stapel-glass refuses self-sampling by the layout tree, whatever layers lie between):
  a page's actions under an outer chrome, icon buttons in content, cards, list rows, overlays drawn in
  place, `GlassChrome.Surface` in content. `GlassSkinTest` renders each inside a captured content area.
- **Navigation island:** destinations are `GlassDefaults.ItemWidth` wide, narrower where the island (with
  the action beside it) would not fit its host. The highlight behind the selected one and the magnifier are
  ovals (`HighlightWidth` × `HighlightHeight`, `MagnifierWidth` × `MagnifierHeight`) that keep their proportions
  when the destinations narrow.
  The magnifier samples an unseen, accent-tinted copy of the glyphs — not the content under the island — and
  only fades, never scales. It needs a backdrop and the blur (Android 12+; the refracted rim 13+); without
  them the island answers taps only.
- **Drag** (`IslandMagnifier.kt`): a pointer (touch, stylus, primary mouse button) moving along the row past
  the touch slop, or resting on it for a long press, raises the magnifier; it follows the pointer, parks at an
  end while the pointer is past it, and selects the destination under it on release (nothing when that is the
  selected one: no reselect, unless the item `opensMenu`, as "More" does). A cancelled gesture selects nothing
  and the magnifier returns to the selected destination.
  A release more than one island height above or below the island, or over the action, cancels; past either end it takes the end destination. The row then takes the pointer in the initial pass, so a drag is never also a click. A tap
  still sends the magnifier from the old destination to the new one; under reduce motion it does not, and a
  drag moves without the springs. One motion runs at a time: a finger takes over a ride in progress.
- **Tabs:** every destination of the island is its own node (role tab, selected, click action, its
  label, `NavigationItemSpec.testTag`) with its own rounded hit target; the drag lives on the row. `NavigationSpec.action` is a round glass island (58 dp) beside the tabs, a
  plain button node.
- **Top bar:** `SkinChrome.floatingTopBar` is true: over a glass host (`LocalGlassBackdrop`) `TopBar`
  draws round glass buttons and a 46 dp glass title pill (avatar, title, status line) over the content,
  which scrolls under them; with no backdrop, or for a collapsing bar, it is Foundation's docked bar.
  `SkinChrome.Surface` is a glass shape (the shell's bar title pill, the chat composer pill).
- **Proven by:** `GlassSkinTest` — the skin contract (`assertSkinContract(GlassSkin)`), island width
  and tap, a click action per tab node, the action island, the oval geometry, the drag (follow, release, cancel, mouse, right to
  left, a held press), the fit in a narrow pane, the
  floating vs docked top bar, pixels of the island over striped content. Gallery baselines under the
  `Glass` skin for the stories that name it (`Story.skins`): `page.bar_over_content`, the shell stories,
  the chat list / thread / replying / two-pane stories.
- **Not here yet:** a glass text field (form fields stay Foundation's: they are content, not chrome);
  a glass navigation rail (with `WideLayout.SidePanel` the foundation rail is used, the action at its top).
