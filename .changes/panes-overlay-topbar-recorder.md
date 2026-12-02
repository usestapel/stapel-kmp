---
level: minor
modules: [stapel-navigation, stapel-navigation-compose, stapel-ui, stapel-ui-material3, stapel-shell, stapel-showcase, stapel-chat-ui]
---
Navigation: a link (and `ReplaceAll`, and the target kept for after sign-in) to a drilled route of a
tab destination opens `[the destination's default route, the route]` in that tab (`syntheticStack`,
`ResolvedNav.tabHome`): a chat thread link lands beside the list on a tablet and backs to it on a phone.
`NavCommand.Replace` / `Navigator.replace(route, twoPane)` opens a fresh entry in one reduction — the
top on a phone, the detail pane's whole stack in two panes.

UI: `TopBarSpec.avatar` (between the navigation and the title) and `TopBarSpec.contentAlpha` (fades the
bar's content, never its background; `StapelPage(topBarBehavior = HideOnScroll)` drives it), both in
`FoundationSkin` and `Material3Skin` and held by the skin contract (`TopBar.avatar`,
`TopBar.contentAlpha`); `StapelPage(avatar = …)`; `StapelScreenTitle(subtitle, avatar)` hands them to the
hosting chrome (`ChromeTitleSpec`). Window-level overlays: `StapelOverlayHost` / `StapelOverlay` (drawn
above the whole host with the caller's locals, platform back first, removed with the caller, in place
without a host); `StapelMediaViewer` is one. The shell is the window's overlay host (its swipe back off
while one is up) and its bar draws a screen's subtitle and avatar.

Showcase: `StoryState(width = …)` pins a state's frame width (gallery, baselines, docs export). The
baseline recorder settles every picture deterministically (scene coroutines on a frame-driven
dispatcher, virtual-time delays, render until idle). New baselines: the shell's tab root at a tablet
width, the chat list beside a thread in the shell, the top bar's avatar and fade.

Chat: the thread's header is the skin's top bar (avatar and status line, also under the shell's bar);
the list replaces the open thread with `Navigator.replace`; the "thread alone" back fallback is gone.
