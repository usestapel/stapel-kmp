---
level: minor
modules: [stapel-navigation, stapel-navigation-compose]
---
Navigation: a screen that is no longer in front pops nothing, a page-slot embed asks as its screen, and a
screen can ask as no screen or learn that its push was not taken.

Upgrade:

- No new required members: `Navigator.unbound` and `Navigator.tryNavigate` have defaults.
- A screen's `back`, `backTo` and `backWithResult` are now dropped once it is no longer in front: a second
  fast call closes nothing, and neither does a coroutine that ends during or after the exit transition.
  Exception: in two panes a list-pane screen's first `back()` closes the detail beside it and leaves the list
  in front, so a second fast call closes the list too.
  `back()` then returns false, which is not "nothing to pop": do not close the app on it from a screen.
- A screen's `finishFlow()` without a flow now finishes that screen's own flow, not the topmost entry's, and
  is dropped once the screen has left every stack.
- A screen outside any flow that calls `finishFlow()` now does nothing: it returns false and logs nothing
  (before, it finished the topmost entry's flow, even one opened above that screen).
- A page-slot embed now asks as the screen hosting it: its pushes and pops are dropped like that screen's,
  and on a detail page they stack in the detail pane. Chrome-slot embeds are unchanged.
- To act regardless, from a screen or a page-slot embed: `navigator.unbound.navigate(route)`,
  `navigator.unbound.back()`. This replaces the cast to `StapelNavigator`, which did not compile in a
  `ScreenScope`.
- To know a push was not taken: `if (!navigator.tryNavigate(route))`.
