---
level: minor
modules: [stapel-navigation, stapel-navigation-compose]
---
Navigation: in two panes a screen opened from the detail pane stacks inside it, and back returns to the
previous detail.

Upgrade:

- A screen's navigator (`ScreenScope.navigator`, `LocalNavigator` inside a screen) now says which entry asks
  (`NavCommand.Push.from`). From the detail pane its `navigate` stacks, with a back arrow
  (`PaneLayout.showsBack`); from the list pane it replaces the detail, as before.
- Such a push is dropped once that screen is no longer in front. A screen that pushes twice in one handler,
  after its own `back()` or `finishFlow`, or from work that outlives it, pushes through the app's navigator, or
  with `(navigator as? StapelNavigator)?.dispatch(NavCommand.Push(route, twoPane = navigator.twoPane))`
  (`Navigator` has no `dispatch`).
- `backWithResult` goes back first and delivers the result after, so a resumed collector is already in front.
- A brick that dispatches `Push` itself changes in nothing until it passes `from`: in two panes it keeps
  replacing the detail and is never dropped.
- `StapelNavigator.boundTo(entryUid)` and `NavCommand.Push.from` are new; a host that draws screens itself
  binds one navigator per entry.
- A dropped push leaves `lastRefusal` as it was; it is reported as `NavReduction.dropped` (`NavDrop`) and
  logged through `StapelLogger` (new last parameter of `StapelNavigator` and `rememberStapelNavigator`;
  `stapel-navigation` now depends on `stapel-runtime`).
- Web history: forward restores a detail chain and reopens a screen that was pushed twice; typing the
  address of the screen already shown costs no Back.
