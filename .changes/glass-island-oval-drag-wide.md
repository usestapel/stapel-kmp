---
level: minor
modules: [stapel-shell, stapel-ui-glass, stapel-app, stapel-ui]
---
**Upgrade:** `GlassDefaults.MagnifierSize` is removed: use `MagnifierWidth` and `MagnifierHeight`. Also, under
a skin whose navigation floats (`GlassSkin`) the shell no longer switches to a rail or a drawer in wide
windows: the island stays at every width, in two panes over the list pane. An app that relied on the side
panel asks for it: `ShellConfig(wideLayout = WideLayout.SidePanel)` or `stapelApp { navigation(wideLayout =
WideLayout.SidePanel) }`. Without it `sidenav.head` / `sidenav.foot` embeds are not drawn under such a skin,
and tabs past `maxTabs` sit behind "More" in wide windows too. Docked skins (Foundation, Material) are
unchanged.

`WideLayout` (`ShellConfig.wideLayout`, `navigation(wideLayout = …)`) names what a wide window shows:
`ListDetail` (default, two panes), `FullScreen` (one full-width screen and the bar, under every skin; back as on a
phone), `SidePanel`.

Glass navigation island: the magnifier and the highlight behind the selected destination are ovals of the same
proportions (`GlassDefaults.HighlightWidth` / `HighlightHeight`). Dragging along the island, by finger or mouse,
raises the magnifier at once (a long press still does); it follows the pointer, a release selects the
destination under it, a cancelled gesture selects nothing. A held press no longer selects twice, and releasing
on the selected destination does not reselect it (an item that `opensMenu`, the new `NavigationItemSpec` flag
the shell sets on "More", is still reported). A release well above or below the island, or over its action,
selects nothing. Destinations narrow when the island and its action do not fit. In right-to-left layouts the
highlight and the magnifier sit on their destination. The magnifier also works on Android 12.
