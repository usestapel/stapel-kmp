# stapel-shell — module map

- **Provides:** `StapelShell` (from a `ShellConfig`, or around an existing navigator),
  `ShellTemplate`, `WideLayout`, `Slots`, `SlotPlan` (+ `offered`), `ShellConfig`, `BadgeSource`, `SectionScreen`,
  `UnavailableScreen`, `ShellTags`, `shellTemplatesJson()` (committed as `shell-templates.json`).
- **Seams:** the skin (`StapelSkin.NavigationBar` / `NavigationRail`, wrappers for list rows,
  surfaces, banners, progress); `SlotPlan` (the scaffold's slot decision); `BadgeSource`;
  `ShellConfig.label` (i18n).
- **Analytics:** `ShellEvents` — `shell.tab.selected` (destination; via bar, rail, drawer or more),
  `shell.section.opened` (destination; via section or drawer), `shell.back.committed` (via button or
  swipe: the swipe through `StapelNavHost(onSwipeBack)`), `shell.action.tapped` (the navigation action).
  Recorded through the specs' `event` (the bar and rail through `StapelNavigationBar/Rail(spec)`).
- **Invariants:** chrome by `StapelTheme.layout.sizeClass` (token breakpoints, window width) — never
  Material's adaptive classes; at most `policy.maxTabs` bar items, the last one "More" on overflow;
  an embed renders only when the plan lists it, its slot is rendered at this width, its `widths`
  allow it and its surface matches the auth state; chrome hides while screens sit above the tab
  host; a refusal (`nav.no_mandate`) and a missing capability are named, never a blank screen;
  `shell-templates.json` equals `shellTemplatesJson()` (drift test).
- **Insets:** `StapelShell(windowInsets = ShellDefaults.windowInsets)` (system bars + display
  cutout; the keyboard stays with the screens). Each chrome keeps the sides it touches clear and
  consumes them for the content, so `StapelPage`'s own safe-area padding never doubles: top bar —
  top and both sides; bottom bar — bottom and both sides; rail / drawer — start and vertical (the
  drawer's surface runs to the edge, its items keep clear; the rail is padded whole), the top bar
  beside it then only top and end. A side no chrome touches (the bottom beside a rail or in the
  `Stack` template) stays with the screen. UI tests inject distinct insets per side.
- **A drilled screen on a phone has the whole window:** the bottom bar is hidden while a screen is
  drilled from the tab and returns at the tab's root, so a composer or a form never sits under it. In
  two panes the navigation stays.
- **Wide windows** (`ShellConfig.wideLayout`, one of three): `ListDetail` (default) — two panes; a docked
  skin has the rail / drawer of the template table beside them; a skin with `floatingNavigation` keeps its bar at every width, with the
  phone's column of the table (`bottombar`, `sheet.foot`, "More" past `maxTabs`; no `sidenav.*` embeds). In
  two panes the bar lies over the list pane, centred on it: that pane alone gets
  `LocalStapelBottomChromeInset` and has the bottom inset consumed, the detail pane keeps its own.
  `FullScreen` — one screen across the window and the skin's bar under every skin, no panel, no second pane:
  the shell draws a phone's stack at any width (a drilled screen covers the window with a back arrow, back
  returns to the screen that opened it, the bar hides meanwhile), while embeds' `widths` still see the real
  width; a `StapelPage` keeps its reading measure unless it passes another `measure`. `SidePanel` — the rail / drawer beside two panes under every skin. `shell-templates.json` is the side
  panel's table.
- **Floating bar:** when the skin's `SkinChrome.floatingNavigation` is true the bottom bar is laid over
  the content (bottom centre, with its window insets), the content area gets the skin's capture
  modifier through `SkinChrome.Host`, and the height the bar covers is published as
  `LocalStapelBottomChromeInset`. Docked skins are laid out exactly as before. With
  `SkinChrome.floatingTopBar` the top bar is laid over the content too (transparent row, the title in
  `SkinChrome.Surface`), the content runs under it and the room it covers is `LocalStapelTopChromeInset`
  (`StapelPage` and the chat screens pad by it).
  The floating bar takes the bottom and side window insets itself (it is placed outside the content box
  that consumes them), so it clears the gesture pill or the three-button bar; `LocalStapelBottomChromeInset`
  covers the inset plus the bar (`ShellInsetsAndPanesUiTest`).
- **Action:** `ShellConfig.action` (`ShellAction`) is one action beside the destinations
  (`NavigationSpec.action`; `ShellTags.Action`); destinations carry `ShellTags.navItem(id)`.
- **Title:** the top bar names the screen on top: the text the screen published with
  `StapelScreenTitle` (stapel-ui; with its subtitle under it, `ShellTags.Subtitle`, and its avatar
  before it through the skin's `Avatar` — a `StapelPage(title, subtitle, avatar)` hosted here hands all
  three over; the shell provides `LocalStapelChromeTitle` to the content while the
  bar shows a title), else the destination's label (`ShellTags.Title`). With a `topbar.center` embed the
  bar shows no title and screens draw their own heading. In two-pane list-detail each pane has its own
  bar (`ShellTags.ListTopBar`, `ShellTags.DetailTopBar`, through `StapelNavHost(paneFrame)`), each with
  its own chrome title; the empty detail placeholder has none.
- **Panes:** the shell passes its width class and its own width (it fills the window) to
  `StapelNavHost`; from `Tablet` up the tab root (plus `PaneRole.List` screens above it) sits in the
  fixed-width list pane (`PaneMetrics`) and drilled screens open in the detail pane beside it, with
  `ShellTags.DetailPlaceholder` (label key `shell.detail.empty`) while it is empty. The primary
  navigation (rail / drawer, or the floating bar) stays while a detail is open; only a cover,
  dialog or sheet over both panes hides it. The top bar's back arrow follows `PaneLayout.showsBack`:
  none on the first detail screen, one when the detail pane has its own screen to return to, every
  drilled screen on a phone. The primary navigation beside or over the list side is `wideLayout`'s; `FullScreen` has no panes.
- **Window overlays:** the shell is the window's `StapelOverlayHost` (stapel-ui): a `StapelOverlay`
  composed by any screen (the media viewer) is drawn above both panes, the bars and the rail, gets the
  window's insets unconsumed, takes platform back before anything else, and turns the phone swipe back
  off while it is up (`ShellOverlayUiTest`, tablet and phone widths).
- **Baselines:** `showcase/stories/shell` (`shell.tab_root`: phone, and a 1024 dp tablet state with the
  rail — the island under `Glass` —, the tab root in the list pane and the detail placeholder; `shell.side_panel`
  and `shell.full_screen`: the other two wide layouts at 1024 dp; `shell.detail_open`: a drilled screen,
  per-pane bars at 1024 dp; `shell.action`; each also under the `Glass` skin); the chat demo's
  `panes.thread_beside_list` shows the bar naming a thread with its avatar and status line.
- **Not here yet:** baselines of the drawer (desktop width) and of every template; the shell's own
  top bar is a row of its own (embeds in start / center / end), not the skin's `TopBar` slot, so a
  skin's bar styling reaches only the avatar and the text styles; the skin's bar / rail colour does not extend under the system bars (the padded area
  shows the shell surface); proof
  that the iOS edge-swipe recognizer fires on a device — stapel-navigation-compose's MODULE.md
  lists what is proven (the in-app swipe and injected back through the same dispatcher, on the iOS
  simulator too) and what is left to an app's XCUITest.
- **Do not:** add Material (dependency gate); add horizontal padding around page content
  (`StapelPage` owns the gutter).
