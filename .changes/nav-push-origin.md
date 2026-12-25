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
  after its own `back()` or `finishFlow`, or from work that outlives it, pushes with
  `dispatch(NavCommand.Push(route, twoPane = twoPane))` or with the app's navigator.
- A brick that dispatches `Push` itself changes in nothing until it passes `from`: in two panes it keeps
  replacing the detail and is never dropped.
- `StapelNavigator.boundTo(entryUid)` and `NavCommand.Push.from` are new; a host that draws screens itself
  binds one navigator per entry.
