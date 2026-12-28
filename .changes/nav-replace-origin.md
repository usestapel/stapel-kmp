---
level: minor
modules: [stapel-navigation, stapel-navigation-compose, stapel-chat-ui]
---
a late `replace` from a screen that is no longer in front no longer lands; use `Navigator.unbound` to navigate regardless

Upgrade:

- No new required members: `Navigator.isInFront` has a default (true).
- The same holds for a screen's `replaceAll`, `selectTab` and `open`. A drop is logged and leaves `lastRefusal`
  as it was, like a dropped push. `open` still returns true for one of the app's links when it is dropped.
- A screen that asks for two changes in one handler (`back()` and then `replaceAll(route)`) has left after the
  first: ask for the second with `navigator.unbound.replaceAll(route)`.
- Unchanged: the app's own navigator, links, sign-in and sign-out, `dispatch`, chrome-slot embeds, and
  `finishFlow(flow)` with a named flow.
- In two panes a list-pane screen's `replace(route)` beside an open detail replaces the detail pane's stack also
  without `twoPane = true` (before, only the detail's top screen).
- `Navigator.isInFront` tells the two reasons of a false `back()` apart:
  `if (!navigator.back() && navigator.isInFront) closeApp()`. An answer that arrives while a dialog covers its
  screen can be kept until `isInFront`.
- Chat: a direct conversation answered while a dialog covers the opening screen or the people picker opens once
  the dialog closes, and never over another screen.
