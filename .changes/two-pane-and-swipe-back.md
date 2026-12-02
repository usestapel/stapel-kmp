---
level: minor
modules: [stapel-navigation, stapel-navigation-compose, stapel-shell]
---
Navigation: the two-pane (list-detail) canon. `NavState.panes` / `paneLayout` split the one stack into
a list pane (the tab root and `PaneRole.List` screens above it), a detail pane with its own back stack
(everything drilled into) and what is drawn over both; `PaneLayout.selected` and `showsBack`;
`PaneMetrics` (list pane 350 dp, 450 dp above a 1100 dp window; two panes from the tablet token
breakpoint). `StapelNavHost` draws drilled screens beside the tab from Tablet up (no longer only
`PaneRole.Detail` beside `PaneRole.List`), takes `windowWidth` and `swipeBack`, provides
`LocalPaneLayout`, and on a phone goes back on a 96 dp horizontal swipe from anywhere through the
platform back channel (`DisableSwipeBack` per screen). The shell keeps the rail / drawer while a
detail is open and shows the back arrow by the pane rule.
